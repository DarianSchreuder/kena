package org.kena.app.data

import org.kena.app.scan.ReaderFormats
import org.kena.core.LfFormat

class StoredReaderFormats(private val settings: SettingDao) : ReaderFormats {
    override suspend fun get(reader: String): LfFormat? =
        settings.get("reader:$reader")?.let { name -> LfFormat.entries.find { it.name == name } }

    override suspend fun save(reader: String, format: LfFormat) = settings.put(Setting("reader:$reader", format.name))
}
