package com.lagradost.cloudstream4.plugins

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.ClassWriter
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.net.URI
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path

/**
 * Extensions built with the Compose compiler plugin read a `$stable` field from the library classes
 * they extend (`Plugin.$stable`, `MainAPI.$stable`, ...): Compose adds one to every class it compiles.
 * The app's copy of the library isn't compiled by Compose, so those reads fail with
 * `NoSuchFieldError: $stable`. This rewrites each such read, where the owner isn't a class of the
 * extension itself, to the constant 0 ("unstable"), which is what the field would hold for these
 * classes and which only Compose's own recomposition ever looks at.
 */
internal object ComposeStability {
    private const val FIELD = "\$stable"

    /** Patches the jar at [jar] in place. Returns how many reads were rewritten. */
    fun patch(jar: Path): Int {
        var total = 0
        FileSystems.newFileSystem(URI.create("jar:" + jar.toUri()), emptyMap<String, Any>()).use { fs ->
            val classes = Files.walk(fs.getPath("/")).use { s -> s.filter { it.toString().endsWith(".class") }.toList() }
            val own = classes.map { it.toString().removePrefix("/").removeSuffix(".class") }.toSet()
            for (file in classes) {
                val bytes = Files.readAllBytes(file)
                if (!contains(bytes, FIELD)) continue
                val (out, n) = rewrite(bytes, own)
                if (n > 0) { Files.write(file, out); total += n }
            }
        }
        return total
    }

    internal fun rewrite(bytes: ByteArray, own: Set<String>): Pair<ByteArray, Int> {
        var count = 0
        val reader = ClassReader(bytes)
        // Replacing one instruction that pushes an int with another keeps stack sizes and frames valid.
        val writer = ClassWriter(reader, 0)
        reader.accept(object : ClassVisitor(Opcodes.ASM9, writer) {
            override fun visitMethod(access: Int, name: String?, desc: String?, sig: String?, ex: Array<out String>?): MethodVisitor {
                val mv = super.visitMethod(access, name, desc, sig, ex)
                return object : MethodVisitor(Opcodes.ASM9, mv) {
                    override fun visitFieldInsn(opcode: Int, owner: String, fieldName: String, fieldDesc: String) {
                        if (opcode == Opcodes.GETSTATIC && fieldName == FIELD && fieldDesc == "I" && owner !in own) {
                            count++
                            super.visitInsn(Opcodes.ICONST_0)
                        } else super.visitFieldInsn(opcode, owner, fieldName, fieldDesc)
                    }
                }
            }
        }, 0)
        return writer.toByteArray() to count
    }

    private fun contains(haystack: ByteArray, text: String): Boolean {
        val needle = text.toByteArray()
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}
