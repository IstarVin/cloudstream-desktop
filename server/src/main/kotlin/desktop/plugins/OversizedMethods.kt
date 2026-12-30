package desktop.plugins

import com.googlecode.d2j.dex.Dex2jar
import com.googlecode.d2j.dex.DexExceptionHandler
import com.googlecode.d2j.dex.ExDex2Asm
import com.googlecode.d2j.node.DexFileNode
import com.googlecode.d2j.reader.DexFileReader
import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.tree.ClassNode
import java.io.IOException

/**
 * Translates again the classes with a method that dex2jar made longer than the JVM's [LIMIT], shrinking those methods
 * with [MethodShrinker] before they are written. A written class can't be repaired: the offsets past 64 KB in it are
 * cut to two bytes. So this asks dex2jar for the class in memory, with the same settings as the whole conversion.
 */
internal object OversizedMethods {
    /** The most bytes of code a method may have. */
    const val LIMIT = 65535

    /** The names and descriptors of the methods in [bytes] with more than [limit] bytes of code. */
    fun find(bytes: ByteArray, limit: Int = LIMIT): Set<Pair<String, String>> {
        if (bytes.size <= limit) return emptySet()
        val reader = ClassReader(bytes)
        val buffer = CharArray(reader.maxStringLength)
        var at = reader.header + 6
        at += 2 + 2 * reader.readUnsignedShort(at)
        val found = mutableSetOf<Pair<String, String>>()
        // The fields, then the methods: the same layout.
        repeat(2) {
            val members = reader.readUnsignedShort(at)
            at += 2
            repeat(members) {
                val name = reader.readUTF8(at + 2, buffer)
                val descriptor = reader.readUTF8(at + 4, buffer)
                val attributes = reader.readUnsignedShort(at + 6)
                at += 8
                repeat(attributes) {
                    // After an attribute's name and length, `Code` has max_stack, max_locals and then its length.
                    if (reader.readUTF8(at, buffer) == "Code" && reader.readInt(at + 10) > limit) found += name to descriptor
                    at += 6 + reader.readInt(at + 2)
                }
            }
        }
        return found
    }

    /** Translates classes of one dex file again; [converter] makes the dex2jar settings the file was converted with. */
    class Retranslator(dex: ByteArray, converter: (ByteArray) -> Dex2jar) {
        private val file = DexFileNode().also { DexFileReader(dex).accept(it, DexFileReader.IGNORE_READ_EXCEPTION) }
        private val classes = file.clzs.associateBy { it.className.removePrefix("L").removeSuffix(";") }
        private val failures = mutableListOf<String>()

        // dex2jar's own translator, which only its `to` can reach: nothing public takes a class in memory.
        private val asm: ExDex2Asm = Class.forName("com.googlecode.d2j.dex.Dex2jar\$2")
            .getDeclaredConstructor(Dex2jar::class.java, DexExceptionHandler::class.java)
            .apply { isAccessible = true }
            .newInstance(converter(dex), Failures(failures)) as ExDex2Asm

        operator fun contains(name: String) = name in classes

        /** The class [name] (`a/b/C`) with its methods of more than [limit] bytes shrunk. */
        fun translate(name: String, limit: Int = LIMIT): ByteArray {
            val node = ClassNode()
            asm.convertClass(classes.getValue(name), { node }, file)
            if (failures.isNotEmpty()) throw IOException("dex2jar couldn't translate $name again: ${failures.first()}")
            // Written once to learn which methods are long: only that tells their length.
            val long = find(write(node), limit)
            node.methods.filter { (it.name to it.desc) in long }.forEach(MethodShrinker::shrink)
            val bytes = write(node)
            find(bytes).firstOrNull()?.let { (method, _) ->
                throw IOException("${name.replace('/', '.')}.$method is too long for the JVM, even shrunk")
            }
            return bytes
        }

        private fun write(node: ClassNode): ByteArray {
            val writer = object : ClassWriter(COMPUTE_FRAMES) {
                /** As dex2jar has it: the classes aren't loaded, so their parents come from the dex. */
                override fun getCommonSuperClass(type1: String, type2: String): String {
                    fun parents(type: String) = generateSequence(type) { classes[it]?.superClass?.removePrefix("L")?.removeSuffix(";") }
                    val first = parents(type1).toSet()
                    return parents(type2).firstOrNull { it in first } ?: "java/lang/Object"
                }
            }
            node.accept(writer)
            return writer.toByteArray()
        }
    }

    private class Failures(private val into: MutableList<String>) : DexExceptionHandler {
        override fun handleFileException(e: Exception) {
            into += "${e.javaClass.simpleName}: ${e.message}"
        }

        override fun handleMethodTranslateException(
            method: com.googlecode.d2j.Method,
            node: com.googlecode.d2j.node.DexMethodNode,
            mv: org.objectweb.asm.MethodVisitor,
            e: Exception,
        ) {
            into += "${method.owner}.${method.name}: ${e.javaClass.simpleName}: ${e.message}"
        }
    }
}
