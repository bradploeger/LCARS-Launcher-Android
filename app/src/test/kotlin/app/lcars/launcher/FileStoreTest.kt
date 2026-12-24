package app.lcars.launcher

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** Copying, moving and deleting, on real files. */
class FileStoreTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun file(path: String, text: String = path) =
        File(temp.root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun tree(folder: File) = folder.walkTopDown().filter { it.isFile }.map { it.relativeTo(folder).path }.sorted().toList()

    @Test
    fun takenNamesGetANumberBeforeTheExtension() {
        file("photo.jpg")
        assertEquals("other.jpg", freeName(temp.root, "other.jpg").name)
        assertEquals("photo (1).jpg", freeName(temp.root, "photo.jpg").name)
        file("photo (1).jpg")
        assertEquals("photo (2).jpg", freeName(temp.root, "photo.jpg").name)
        file(".hidden")
        assertEquals(".hidden (1)", freeName(temp.root, ".hidden").name)
    }

    @Test
    fun copyKeepsTheOriginalItsContentsAndItsDate() {
        file("a/one.txt").setLastModified(1_000_000_000_000)
        file("a/deep/.two")
        File(temp.root, "a/empty").mkdir()
        copyTree(File(temp.root, "a"), File(temp.root, "b"))
        assertEquals(listOf("deep/.two", "one.txt"), tree(File(temp.root, "a")))
        assertEquals(listOf("deep/.two", "one.txt"), tree(File(temp.root, "b")))
        assertTrue(File(temp.root, "b/empty").isDirectory)
        assertEquals("a/one.txt", File(temp.root, "b/one.txt").readText())
        assertEquals(1_000_000_000_000, File(temp.root, "b/one.txt").lastModified())
    }

    @Test
    fun nothingIsEverReplaced() {
        val from = file("new.txt")
        val taken = file("taken.txt", "keep me")
        assertThrows(IOException::class.java) { copyTree(from, taken) }
        assertThrows(IOException::class.java) { moveTree(from, taken) }
        assertEquals("keep me", taken.readText())
        assertTrue(from.exists())
        val folder = file("folder/inside.txt").parentFile!!
        assertThrows(IOException::class.java) { copyTree(file("other/x").parentFile!!, folder) }
        assertEquals(listOf("inside.txt"), tree(folder))
    }

    @Test
    fun aFailedCopyLeavesNothingBehind() {
        file("a/one.txt")
        // A link to nowhere cannot be read, so the copy fails partway.
        Files.createSymbolicLink(File(temp.root, "a/broken").toPath(), File(temp.root, "nowhere").toPath())
        assertThrows(IOException::class.java) { copyTree(File(temp.root, "a"), File(temp.root, "b")) }
        assertFalse(File(temp.root, "b").exists())
        assertTrue(File(temp.root, "a/one.txt").exists())
    }

    @Test
    fun deleteDoesNotFollowLinksOutOfTheFolder() {
        val safe = file("safe/keep.txt")
        file("a/one.txt")
        Files.createSymbolicLink(File(temp.root, "a/link").toPath(), safe.parentFile!!.toPath())
        deleteTree(File(temp.root, "a"))
        assertFalse(File(temp.root, "a").exists())
        assertTrue(safe.exists())
    }

    @Test
    fun aFolderIsNotWithinOneWithASimilarName() {
        val a = file("music/x").parentFile!!
        val b = file("music 2/x").parentFile!!
        assertTrue(a.isWithin(a))
        assertTrue(File(a, "x").isWithin(a))
        assertFalse(b.isWithin(a))
        assertFalse(File(a, "../music 2").isWithin(a))
    }
}
