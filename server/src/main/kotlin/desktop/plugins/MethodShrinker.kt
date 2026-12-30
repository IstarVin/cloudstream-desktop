package desktop.plugins

import org.objectweb.asm.Opcodes
import org.objectweb.asm.Type
import org.objectweb.asm.tree.AbstractInsnNode
import org.objectweb.asm.tree.IincInsnNode
import org.objectweb.asm.tree.JumpInsnNode
import org.objectweb.asm.tree.LabelNode
import org.objectweb.asm.tree.LdcInsnNode
import org.objectweb.asm.tree.LookupSwitchInsnNode
import org.objectweb.asm.tree.MethodNode
import org.objectweb.asm.tree.TableSwitchInsnNode
import org.objectweb.asm.tree.VarInsnNode
import java.util.BitSet

/**
 * Makes the bytecode of a method dex2jar translated smaller, for one that came out over the JVM's 64 KB. Most of such a
 * method is copies from one local to another, which Android's registers didn't need: dex2jar adds them where values
 * meet. Every def-use chain gets a local of its own, chains that are only copies of each other then share one, and the
 * copies go. What the method does is unchanged; its stack map frames have to be computed again.
 */
internal object MethodShrinker {
    fun shrink(method: MethodNode) {
        while (dropDeadCopies(method)) Unit
        split(method)
        share(method)
        while (dropDeadCopies(method)) Unit
        method.localVariables = null
        method.visibleLocalVariableAnnotations = null
        method.invisibleLocalVariableAnnotations = null
    }

    /** Where control can go from each instruction, and which locals are read at or after it. */
    private class Flow(method: MethodNode) {
        val code: Array<AbstractInsnNode> = method.instructions.toArray()
        val next: Array<IntArray>
        val handlers: Array<IntArray>
        val live = Array(code.size) { BitSet() }

        init {
            val at = HashMap<AbstractInsnNode, Int>(code.size * 2)
            code.forEachIndexed { i, x -> at[x] = i }
            fun index(label: LabelNode) = at.getValue(label)
            val caught = Array(code.size) { ArrayList<Int>(0) }
            for (t in method.tryCatchBlocks) for (i in index(t.start) until index(t.end)) caught[i] += index(t.handler)
            handlers = Array(code.size) { caught[it].toIntArray() }
            next = Array(code.size) { i ->
                val x = code[i]
                val op = x.opcode
                when {
                    x is JumpInsnNode -> if (op == Opcodes.GOTO) intArrayOf(index(x.label)) else intArrayOf(index(x.label), i + 1)
                    x is TableSwitchInsnNode -> (x.labels + x.dflt).map(::index).toIntArray()
                    x is LookupSwitchInsnNode -> (x.labels + x.dflt).map(::index).toIntArray()
                    op in Opcodes.IRETURN..Opcodes.RETURN || op == Opcodes.ATHROW || i + 1 == code.size -> IntArray(0)
                    else -> intArrayOf(i + 1)
                }
            }
            var changed = true
            while (changed) {
                changed = false
                for (i in code.indices.reversed()) {
                    val x = code[i]
                    val set = BitSet()
                    for (n in next[i]) set.or(live[n])
                    if (x is VarInsnNode) if (isStore(x.opcode)) set.clear(x.`var`) else set.set(x.`var`)
                    if (x is IincInsnNode) set.set(x.`var`)
                    // A handler can be entered before the instruction has written anything.
                    for (h in handlers[i]) set.or(live[h])
                    if (set != live[i]) {
                        live[i] = set
                        changed = true
                    }
                }
            }
        }

        /** The locals read after instruction [i], on a normal or an exception path. */
        fun liveAfter(i: Int): BitSet = BitSet().also { set ->
            for (n in next[i]) set.or(live[n])
            for (h in handlers[i]) set.or(live[h])
        }
    }

    private fun isStore(op: Int) = op in Opcodes.ISTORE..Opcodes.ASTORE

    private fun width(x: AbstractInsnNode) =
        if (x.opcode == Opcodes.LLOAD || x.opcode == Opcodes.DLOAD || x.opcode == Opcodes.LSTORE || x.opcode == Opcodes.DSTORE) 2 else 1

    /** The slots the parameters arrive in, each with its width. */
    private fun parameters(method: MethodNode): Map<Int, Int> = buildMap {
        var slot = 0
        if (method.access and Opcodes.ACC_STATIC == 0) put(slot++, 1)
        for (type in Type.getArgumentTypes(method.desc)) {
            put(slot, type.size)
            slot += type.size
        }
    }

    /** One more than the highest local in use; dex2jar leaves `maxLocals` unset. */
    private fun localCount(code: Array<AbstractInsnNode>, parameters: Map<Int, Int>): Int {
        var count = parameters.entries.maxOfOrNull { it.key + it.value } ?: 0
        for (x in code) {
            if (x is VarInsnNode) count = maxOf(count, x.`var` + width(x))
            if (x is IincInsnNode) count = maxOf(count, x.`var` + 1)
        }
        return count
    }

    /** Labels something jumps to or a range starts or ends on: two instructions with one between aren't a pair. */
    private fun targets(method: MethodNode): Set<LabelNode> = buildSet {
        for (x in method.instructions) when (x) {
            is JumpInsnNode -> add(x.label)
            is TableSwitchInsnNode -> addAll(x.labels + x.dflt)
            is LookupSwitchInsnNode -> addAll(x.labels + x.dflt)
        }
        for (t in method.tryCatchBlocks) addAll(listOf(t.start, t.end, t.handler))
    }

    /** The instruction before [store] when all it does is push the value that is stored: a load or a constant. */
    private fun pushBefore(store: AbstractInsnNode, targets: Set<LabelNode>): AbstractInsnNode? {
        var x = store.previous
        while (x != null && x.opcode < 0) {
            if (x in targets) return null
            x = x.previous
        }
        val op = x?.opcode ?: return null
        val pure = op in Opcodes.ILOAD..Opcodes.ALOAD || op in Opcodes.ACONST_NULL..Opcodes.SIPUSH ||
            // A class or method handle constant can fail to resolve, so those stay.
            (x is LdcInsnNode && (x.cst is String || x.cst is Number))
        return x.takeIf { pure }
    }

    /** Removes pushes stored to a local nothing reads again, and loads stored back where they came from. */
    private fun dropDeadCopies(method: MethodNode): Boolean {
        val flow = Flow(method)
        val targets = targets(method)
        var changed = false
        flow.code.forEachIndexed { i, x ->
            if (x !is VarInsnNode || !isStore(x.opcode)) return@forEachIndexed
            val push = pushBefore(x, targets) ?: return@forEachIndexed
            if ((push is VarInsnNode && push.`var` == x.`var`) || !flow.liveAfter(i)[x.`var`]) {
                method.instructions.remove(push)
                method.instructions.remove(x)
                changed = true
            }
        }
        // A range with no instructions left is not a valid one.
        if (changed) method.tryCatchBlocks.removeIf { t ->
            generateSequence<AbstractInsnNode>(t.start) { it.next }.takeWhile { it !== t.end }.none { it.opcode >= 0 }
        }
        return changed
    }

    /**
     * Gives every def-use chain a number of its own as its local, so that only values needed at the same time are in
     * each other's way. Parameters keep theirs. The numbers aren't slots yet: [share] assigns those.
     */
    private fun split(method: MethodNode) {
        val flow = Flow(method)
        val parameters = parameters(method)
        val count = localCount(flow.code, parameters)
        val renamed = IntArray(flow.code.size) { -1 }
        var fresh = parameters.entries.maxOfOrNull { it.key + it.value } ?: 0
        val group = IntArray(flow.code.size)
        for (local in 0 until count) {
            // Join the instructions the local's value is carried between.
            for (i in group.indices) group[i] = i
            flow.code.forEachIndexed { i, x ->
                val defines = x is VarInsnNode && isStore(x.opcode) && x.`var` == local
                if (!defines && flow.live[i][local]) {
                    for (n in flow.next[i]) if (flow.live[n][local]) group[find(group, i)] = find(group, n)
                }
                for (h in flow.handlers[i]) if (flow.live[h][local]) group[find(group, i)] = find(group, h)
            }
            val chains = HashMap<Int, Int>()
            if (local in parameters && flow.live[0][local]) chains[find(group, 0)] = local
            flow.code.forEachIndexed { i, x ->
                val at = when {
                    x is VarInsnNode && x.`var` == local && isStore(x.opcode) -> flow.next[i].firstOrNull { flow.live[it][local] } ?: -1
                    x is VarInsnNode && x.`var` == local -> i
                    x is IincInsnNode && x.`var` == local -> i
                    else -> return@forEachIndexed
                }
                renamed[i] = if (at < 0) fresh++ else chains.getOrPut(find(group, at)) { fresh++ }
            }
        }
        flow.code.forEachIndexed { i, x ->
            if (x is VarInsnNode) x.`var` = renamed[i]
            if (x is IincInsnNode) x.`var` = renamed[i]
        }
    }

    /** Puts a value and its copy in one local where the two never differ while both are needed, and assigns the slots. */
    private fun share(method: MethodNode) {
        val flow = Flow(method)
        val targets = targets(method)
        val parameters = parameters(method)
        val count = localCount(flow.code, parameters)
        val width = IntArray(count)
        val uses = IntArray(count)
        val clash = Array(count) { BitSet() }
        val copies = ArrayList<Pair<Int, Int>>()
        parameters.forEach { (slot, size) -> width[slot] = size }

        fun clashes(a: Int, b: Int) {
            clash[a].set(b)
            clash[b].set(a)
        }
        flow.code.forEachIndexed { i, x ->
            val local = when (x) {
                is VarInsnNode -> x.`var`
                is IincInsnNode -> x.`var`
                else -> return@forEachIndexed
            }
            uses[local]++
            width[local] = maxOf(width[local], width(x))
            if (x is VarInsnNode && !isStore(x.opcode)) return@forEachIndexed
            val source = if (x is VarInsnNode) (pushBefore(x, targets) as? VarInsnNode)?.`var` ?: -1 else -1
            if (source >= 0) copies += source to local
            flow.liveAfter(i).stream().forEach { if (it != local && it != source) clashes(local, it) }
        }
        // The parameters are all written on entry.
        val entry = flow.live.firstOrNull()?.clone() as BitSet? ?: BitSet()
        parameters.keys.forEach(entry::set)
        for (p in parameters.keys) entry.stream().forEach { if (it != p) clashes(p, it) }

        val group = IntArray(count) { it }
        for ((from, to) in copies) {
            var keep = find(group, from)
            var join = find(group, to)
            if (keep == join || clash[keep][join] || width[keep] != width[join]) continue
            if (join in parameters) keep = join.also { join = keep }
            if (join in parameters) continue
            group[join] = keep
            uses[keep] += uses[join]
            clash[join].stream().forEach {
                clash[it].clear(join)
                clashes(keep, it)
            }
        }

        val slot = IntArray(count) { -1 }
        parameters.keys.forEach { slot[it] = it }
        var top = parameters.entries.maxOfOrNull { it.key + it.value } ?: 0
        // The most used get the low slots, whose instructions are shorter.
        for (g in (0 until count).filter { find(group, it) == it && width[it] > 0 && slot[it] < 0 }.sortedByDescending { uses[it] }) {
            val taken = BitSet()
            clash[g].stream().forEach {
                val other = find(group, it)
                if (slot[other] >= 0) taken.set(slot[other], slot[other] + maxOf(1, width[other]))
            }
            var free = 0
            while (taken[free] || (width[g] == 2 && taken[free + 1])) free++
            slot[g] = free
            top = maxOf(top, free + width[g])
        }
        flow.code.forEach { x ->
            if (x is VarInsnNode) x.`var` = slot[find(group, x.`var`)]
            if (x is IincInsnNode) x.`var` = slot[find(group, x.`var`)]
        }
        method.maxLocals = top
    }

    private fun find(group: IntArray, i: Int): Int {
        var x = i
        while (group[x] != x) {
            group[x] = group[group[x]]
            x = group[x]
        }
        return x
    }
}
