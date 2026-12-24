package io.github.jonjonesbr.xisokit.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import java.util.zip.CRC32

/** Imagens cortadas, imagens de outras ferramentas e a conferência completa do conteúdo. */
class ImageRobustnessTest {

    private val rootTable = (Xdvdfs.ROOT_SECTOR * Xdvdfs.SECTOR).toInt()

    private fun XisoNode.add(name: String, size: Int): XisoNode {
        children.add(XisoNode.file(name, size.toLong()) { ByteArrayInputStream(ByteArray(size) { 7 }) })
        return this
    }

    private fun XisoNode.addDir(name: String): XisoNode = XisoNode.directory(name).also { children.add(it) }

    private fun build(root: XisoNode): ByteArray {
        val out = ByteArrayOutputStream()
        XisoWriter.write(XisoWriter.plan(root), out) { _, _, _ -> true }
        return out.toByteArray()
    }

    private fun game(): XisoNode {
        val root = XisoNode.directory("").add("default.xbe", 5000).add("vazio.bin", 0).add("a.bin", 100_000)
        val media = root.addDir("media")
        for (i in 0 until 200) media.add("arquivo_$i.dat", 3000)
        return root
    }

    /** Posição da entrada com esse nome na tabela da raiz. */
    private fun entryOffset(image: ByteArray, name: String): Int {
        val bytes = name.toByteArray()
        for (o in rootTable until rootTable + Xdvdfs.SECTOR - 32 step 4) {
            val len = image[o + 13].toInt() and 0xFF
            if (len == bytes.size && image.copyOfRange(o + 14, o + 14 + len).contentEquals(bytes)) return o
        }
        error("Entrada não encontrada: $name")
    }

    private fun assertProblem(kind: ProblemKind, path: String?, block: () -> Unit) {
        try {
            block()
            fail("Deveria falhar com $kind")
        } catch (e: XisoException) {
            assertEquals(kind, e.problems.first().kind)
            if (path != null) assertEquals(listOf(path), e.problems.first().args)
        }
    }

    @Test
    fun imageCutInsideATableSaysWhichFolder() {
        val bytes = build(game())
        val media = XisoImage.open(MemorySource(bytes)).readTree().children.first { it.name == "media" }
        val cut = bytes.copyOf((media.sector * Xdvdfs.SECTOR).toInt() + 100)
        assertProblem(ProblemKind.CORRUPT_IMAGE, "/media") { XisoImage.open(MemorySource(cut)).readTree() }
    }

    @Test
    fun imageCutInsideTheContentListsTheLostFiles() {
        val bytes = build(game())
        val a = XisoImage.open(MemorySource(bytes)).readTree().children.first { it.name == "media" }
        val end = (a.sector * Xdvdfs.SECTOR + a.size).toInt() + 3 * 4096
        val img = XisoImage.open(MemorySource(bytes.copyOf(end)))
        val all = XisoImage.flatten(img.readTree())
        val lost = img.truncatedFiles(all)
        assertEquals(197, lost.size)
        assertProblem(ProblemKind.CORRUPT_IMAGE, lost.last().path) { img.openFile(lost.last()).readBytes() }
    }

    @Test
    fun completeImageHasNoLostFiles() {
        val img = XisoImage.open(MemorySource(build(game())))
        assertTrue(img.truncatedFiles(XisoImage.flatten(img.readTree())).isEmpty())
    }

    @Test
    fun emptyFileWithInvalidSectorIsAccepted() {
        val bytes = build(game())
        Xdvdfs.put32(bytes, entryOffset(bytes, "vazio.bin") + 4, 0xFFFFFFFFL)
        val img = XisoImage.open(MemorySource(bytes))
        val empty = img.readTree().children.first { it.name == "vazio.bin" }
        assertTrue(img.isInsideImage(empty))
        assertEquals(0, img.openFile(empty).readBytes().size)
    }

    @Test
    fun paddingInTheRightPointerMeansNoSubtree() {
        val bytes = build(game())
        val leaf = listOf("a.bin", "default.xbe", "media", "vazio.bin").map { entryOffset(bytes, it) }
            .first { Xdvdfs.u16(bytes, it + 2) == 0 }
        Xdvdfs.put16(bytes, leaf + 2, Xdvdfs.PAD_OFFSET)
        assertEquals(4, XisoImage.open(MemorySource(bytes)).readTree().children.size)
    }

    @Test
    fun pointerIntoPaddingContinuesInTheNextSector() {
        // Uma pasta com tabela de vários setores: o fim de cada setor é preenchimento.
        val root = XisoNode.directory("")
        for (i in 0 until 200) root.add("arquivo_com_nome_longo_$i.dat", 10)
        val bytes = build(root)
        val tableEnd = rootTable + XisoWriter.plan(root).root.tableSize.toInt()
        var changed = false
        var o = rootTable
        while (o < tableEnd && !changed) {
            for (field in listOf(0, 2)) {
                val target = Xdvdfs.u16(bytes, o + field) * 4
                val lastPad = target - 4
                if (target > 0 && target % Xdvdfs.SECTOR == 0 && Xdvdfs.u16(bytes, rootTable + lastPad) == Xdvdfs.PAD_OFFSET) {
                    Xdvdfs.put16(bytes, o + field, lastPad / 4)
                    changed = true
                    break
                }
            }
            o += 4
        }
        assertTrue("Nenhum ponteiro para início de setor", changed)
        assertEquals(200, XisoImage.open(MemorySource(bytes)).readTree().children.size)
    }

    @Test
    fun loopInTheTableIsRejected() {
        val bytes = build(game())
        val leaf = listOf("a.bin", "default.xbe", "media", "vazio.bin").map { entryOffset(bytes, it) }
            .first { Xdvdfs.u16(bytes, it + 2) == 0 && it != rootTable }
        Xdvdfs.put16(bytes, leaf + 2, (leaf - rootTable) / 4)
        assertProblem(ProblemKind.CORRUPT_IMAGE, "/") { XisoImage.open(MemorySource(bytes)).readTree() }
    }

    @Test
    fun checksumMatchesWhatWasWritten() {
        val out = ByteArrayOutputStream()
        val written = XisoWriter.write(XisoWriter.plan(game()), out) { _, _, _ -> true }
        val bytes = out.toByteArray()
        assertEquals(CRC32().apply { update(bytes) }.value, written)
        var progress = 0L
        assertEquals(written, MemorySource(bytes).crc32 { progress = it })
        assertEquals(bytes.size.toLong(), progress)
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        assertFalse(written == MemorySource(bytes).crc32())
        try {
            MemorySource(bytes).crc32(isCancelled = { true })
            fail("Deveria cancelar")
        } catch (e: CancellationException) {
            // esperado
        }
    }

    @Test
    fun gameFolderIsFoundInsideAParentFolder() {
        assertNull(game().findGameFolder())
        val parent = XisoNode.directory("").add("leia-me.txt", 3)
        val outer = parent.addDir("Jogos")
        val inner = outer.addDir("Meu Jogo").add("DEFAULT.XBE", 5000)
        val found = parent.findGameFolder()
        assertEquals("Jogos/Meu Jogo", found?.first)
        assertTrue(found?.second === inner)
        // Com dois jogos no mesmo nível, o app não escolhe por conta própria.
        outer.addDir("Outro Jogo").add("default.xbe", 5000)
        assertNull(parent.findGameFolder())
        assertNull(XisoNode.directory("").add("a.txt", 1).findGameFolder())
    }

    @Test
    fun xbox360GameIsRecognized() {
        fun root(vararg names: String): XisoEntry {
            val node = XisoNode.directory("")
            names.forEach { node.add(it, 10) }
            return XisoImage.open(MemorySource(build(node))).readTree()
        }
        assertTrue(XisoImage.isXbox360(root("default.xex")))
        assertFalse(XisoImage.isXbox360(root("default.xbe")))
        assertFalse(XisoImage.isXbox360(root("default.xbe", "default.xex")))
        assertFalse(XisoImage.isXbox360(root("a.txt")))
    }
}
