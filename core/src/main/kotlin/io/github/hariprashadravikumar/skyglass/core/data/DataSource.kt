package io.github.hariprashadravikumar.skyglass.core.data

import java.io.File
import java.io.InputStream

/** Opens the bundled data files by name. Android reads them from assets, the JVM from a folder. */
fun interface DataSource {
    fun open(name: String): InputStream
}

class FolderDataSource(private val dir: File) : DataSource {
    override fun open(name: String): InputStream = File(dir, name).inputStream().buffered()
}
