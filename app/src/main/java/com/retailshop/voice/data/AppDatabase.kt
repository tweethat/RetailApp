package com.retailshop.voice.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        StaffProfileEntity::class,
        ShopSetupEntity::class,
        PosFeeTierEntity::class,
        ProductEntity::class,
        LedgerTransactionEntity::class,
        LedgerLineEntity::class,
        AuditLogEntity::class,
        CounterpartyEntity::class,
        SettlementEntity::class,
        ProviderAccountEntity::class,
        PosReconciliationEntity::class
    ],
    version = 2,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun staffDao(): StaffDao
    abstract fun setupDao(): SetupDao
    abstract fun productDao(): ProductDao
    abstract fun transactionDao(): TransactionDao
    abstract fun auditDao(): AuditDao
    abstract fun counterpartyDao(): CounterpartyDao
    abstract fun settlementDao(): SettlementDao
    abstract fun providerAccountDao(): ProviderAccountDao
    abstract fun posReconciliationDao(): PosReconciliationDao

    companion object {
        @Volatile
        private var INSTANCE: AppDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ledger_transactions ADD COLUMN counterpartyId INTEGER")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `counterparties` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `type` TEXT NOT NULL,
                        `phone` TEXT NOT NULL,
                        `openingBalance` REAL NOT NULL,
                        `notes` TEXT NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_counterparties_type` ON `counterparties` (`type`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_counterparties_name` ON `counterparties` (`name`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `settlements` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `date` TEXT NOT NULL,
                        `settlementType` TEXT NOT NULL,
                        `counterpartyId` INTEGER NOT NULL,
                        `counterpartyName` TEXT NOT NULL,
                        `amount` REAL NOT NULL,
                        `paymentMethod` TEXT NOT NULL,
                        `accountProvider` TEXT NOT NULL,
                        `paymentChannel` TEXT NOT NULL,
                        `reference` TEXT NOT NULL,
                        `linkedTransactionId` INTEGER,
                        `status` TEXT NOT NULL,
                        `statusNote` TEXT NOT NULL,
                        `idempotencyHash` TEXT NOT NULL,
                        `createdByStaffId` INTEGER NOT NULL,
                        `createdByName` TEXT NOT NULL,
                        `approvedByStaffId` INTEGER,
                        `approvedByName` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_settlements_date` ON `settlements` (`date`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_settlements_counterpartyId` ON `settlements` (`counterpartyId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_settlements_status` ON `settlements` (`status`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `provider_accounts` (
                        `providerName` TEXT NOT NULL,
                        `accountType` TEXT NOT NULL,
                        `openingBalance` REAL NOT NULL,
                        `isActive` INTEGER NOT NULL,
                        PRIMARY KEY(`providerName`)
                    )
                    """.trimIndent()
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `pos_reconciliations` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `date` TEXT NOT NULL,
                        `expectedCash` REAL NOT NULL,
                        `countedCash` REAL NOT NULL,
                        `expectedProviderTotal` REAL NOT NULL,
                        `countedProviderTotal` REAL NOT NULL,
                        `providerBreakdownSummary` TEXT NOT NULL,
                        `checkVariance` REAL NOT NULL,
                        `notes` TEXT NOT NULL,
                        `closedByStaffId` INTEGER NOT NULL,
                        `closedByName` TEXT NOT NULL,
                        `createdAt` INTEGER NOT NULL
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_pos_reconciliations_date` ON `pos_reconciliations` (`date`)")
            }
        }

        fun getInstance(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "retail_shop_offline.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .setJournalMode(JournalMode.WRITE_AHEAD_LOGGING)
                    .build()
                    .also { INSTANCE = it }
            }
        }

        fun closeAndClearInstance() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
            }
        }
    }
}
