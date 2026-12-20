package io.github.hariprashadravikumar.skyglass.core

import io.github.hariprashadravikumar.skyglass.core.data.FolderDataSource
import io.github.hariprashadravikumar.skyglass.core.data.SkyData
import java.io.File

object TestData {
    val dir: File = File(System.getProperty("skydata.dir") ?: "../skydata")
    val sky: SkyData by lazy { SkyData.load(FolderDataSource(dir)) }
}
