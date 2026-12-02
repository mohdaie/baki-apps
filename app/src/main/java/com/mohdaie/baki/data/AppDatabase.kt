package com.mohdaie.baki.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        TransactionEntity::class,
        PendingEntity::class,
        CommitmentEntity::class,
        CommitmentPaymentEntity::class,
        BudgetEntity::class,
        MerchantRuleEntity::class,
        AppSourceEntity::class,
        SettingEntity::class,
        NotifPatternEntity::class,
        MerchantTypeEntity::class,
    ],
    version = 3,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dao(): BakiDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "baki.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                .build()

        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transactions ADD COLUMN commitmentId INTEGER")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pending ADD COLUMN reason TEXT")
                db.execSQL("ALTER TABLE pending ADD COLUMN fingerprint TEXT")
                db.execSQL("ALTER TABLE pending ADD COLUMN parsedType TEXT")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `notif_patterns` (`fingerprint` TEXT NOT NULL, `packageName` TEXT NOT NULL, " +
                        "`sample` TEXT NOT NULL, `ignoredCount` INTEGER NOT NULL, `savedCount` INTEGER NOT NULL, " +
                        "`autoIgnore` INTEGER NOT NULL, `skippedCount` INTEGER NOT NULL, `lastSeen` INTEGER NOT NULL, " +
                        "PRIMARY KEY(`fingerprint`))",
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `merchant_types` (`merchantKey` TEXT NOT NULL, `type` TEXT NOT NULL, " +
                        "PRIMARY KEY(`merchantKey`))",
                )
            }
        }
    }
}
