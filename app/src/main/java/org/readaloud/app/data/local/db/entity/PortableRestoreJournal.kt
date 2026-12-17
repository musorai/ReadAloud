package org.readaloud.app.data.local.db.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "portable_restore_journal")
data class PortableRestoreJournal(@PrimaryKey val id: Int = 0, val patch: String)
