package desktop

import desktop.plugins.MethodShrinker
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodNode
import kotlin.test.Test
import kotlin.test.assertEquals

/** Code whose locals are moved around, kept across handlers and reused: what [MethodShrinker] must not change. */
object ShrinkSample {
    @JvmStatic
    fun rotate(times: Int): String {
        var a = "a"
        var b = "b"
        var c = "c"
        repeat(times) {
            val first = a
            a = b
            b = c
            c = first
        }
        return a + b + c
    }

    @JvmStatic
    fun caught(values: IntArray): String {
        var seen = "none"
        var before = seen
        var sum = 0L
        var halves = 0.0
        for (value in values) {
            try {
                before = seen
                seen = "in $value"
                sum += value
                check(value >= 0)
                halves += 1.5
                seen = "past $value"
                check(value != 7)
            } catch (_: IllegalStateException) {
                seen = "caught $seen after $before"
            } finally {
                sum++
            }
        }
        return "$seen, $before, $sum, $halves"
    }

    @JvmStatic
    fun wide(start: Long, step: Double, rounds: Int): String {
        var x = start
        var y = x + 1
        var z = step
        var left = rounds
        while (left > 0) {
            val kept = x
            x = y
            y = kept + y
            z += y
            left -= 1
        }
        return "$x $y $z $left"
    }

    @JvmStatic
    fun branches(input: List<String?>): String {
        var last: String? = null
        var longest = ""
        var nulls = 0
        for ((i, item) in input.withIndex()) {
            val copy = last
            last = item
            when {
                item == null -> nulls++
                item.length > longest.length -> longest = item
                i % 2 == 0 -> last = copy
                else -> last = longest
            }
        }
        return "$last|$longest|$nulls"
    }
}

class MethodShrinkerTest {
    private val original = ShrinkSample::class.java
    private val bytes = original.getResourceAsStream("ShrinkSample.class")!!.readBytes()

    private fun shrunk(): Class<*> {
        val node = ClassNode().also { ClassReader(bytes).accept(it, ClassReader.SKIP_FRAMES) }
        node.methods.filter { !it.name.startsWith("<") }.forEach(MethodShrinker::shrink)
        val written = ClassWriter(ClassWriter.COMPUTE_FRAMES).also(node::accept).toByteArray()
        val loader = object : ClassLoader(original.classLoader) {
            override fun loadClass(name: String, resolve: Boolean): Class<*> =
                if (name == original.name) findLoadedClass(name) ?: defineClass(name, written, 0, written.size)
                else super.loadClass(name, resolve)
        }
        return Class.forName(original.name, true, loader)
    }

    @Test
    fun shrunkMethodsVerifyAndAnswerAsBefore() {
        val copy = shrunk()
        fun same(method: String, vararg args: Any) {
            fun call(type: Class<*>) = type.declaredMethods.single { it.name == method }.invoke(null, *args)
            assertEquals(call(original), call(copy), "$method(${args.joinToString()})")
        }
        for (times in 0..4) same("rotate", times)
        for (values in listOf(intArrayOf(), intArrayOf(1, 2), intArrayOf(1, -1, 3), intArrayOf(7), intArrayOf(-2, 7, -3, 5))) same("caught", values)
        for (rounds in 0..5) same("wide", 3L, 0.5, rounds)
        same("branches", listOf<String?>())
        same("branches", listOf("ab", null, "a", "abcd", "x", "y", null, "z"))
    }

    /** A value handed down a row of locals, as dex2jar leaves where paths meet. */
    @Test
    fun copiesBetweenLocalsGo() {
        val method = MethodNode(Opcodes.ACC_STATIC, "pass", "(Ljava/lang/String;)Ljava/lang/String;", null, null)
        method.visitVarInsn(Opcodes.ALOAD, 0)
        for (local in 1..300) {
            method.visitVarInsn(Opcodes.ASTORE, local)
            method.visitVarInsn(Opcodes.ALOAD, local)
        }
        method.visitInsn(Opcodes.ARETURN)

        MethodShrinker.shrink(method)

        assertEquals(listOf(Opcodes.ALOAD, Opcodes.ARETURN), method.instructions.map { it.opcode })
        assertEquals(1, method.maxLocals)
    }
}
