package app.adto

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.objectweb.asm.ClassReader
import org.objectweb.asm.Opcodes
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode

/** [JavaApiTest] is only a proof when it leaves nothing out. */
class JavaApiCoverageTest {
    private fun read(name: String) = ClassNode().also { node ->
        javaClass.getResourceAsStream("/$name.class")!!.use { ClassReader(it).accept(node, ClassReader.SKIP_DEBUG) }
    }

    @Test
    fun `the Java test uses every call, every setting and every field of an error`() {
        val used = File(JavaApiTest::class.java.protectionDomain!!.codeSource.location.toURI())
            .resolve("app/adto").list()!!.filter { it.startsWith("JavaApiTest") }
            .flatMap { read("app/adto/${it.removeSuffix(".class")}").methods }
            .flatMap { it.instructions.toArray().toList() }
            .filterIsInstance<MethodInsnNode>().map { "${it.owner}.${it.name}${it.desc}" }.toSet()

        val builders = listOf("AdtoConfig", "AdtoUser", "AdtoConversion", "AdtoLinkRequest").map { "app/adto/$it\$Builder" }
        val public = (listOf("app/adto/Adto", "app/adto/AdtoConfig", "app/adto/AdtoError") + builders).flatMap { owner ->
            read(owner).methods
                .filter { it.access and Opcodes.ACC_PUBLIC != 0 && it.access and Opcodes.ACC_SYNTHETIC == 0 }
                // Those of Kotlin's `internal` have a "$" in their name.
                .filter { '$' !in it.name && it.name !in setOf("toString", "<clinit>") }
                .map { "$owner.${it.name}${it.desc}" }
        }
        assertTrue("$public", public.size > 60)
        // The constructor of an error is internal, which Java's own byte code cannot say.
        assertEquals(emptyList<String>(), public.filter { it !in used && !it.startsWith("app/adto/AdtoError.<init>") })
    }
}
