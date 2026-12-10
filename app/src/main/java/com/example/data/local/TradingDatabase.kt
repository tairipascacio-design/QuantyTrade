package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "trade_records")
data class TradeRecordEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val positionId: String,
    val symbol: String,
    val engine: String,
    val side: String,
    val entryPrice: Double,
    val exitPrice: Double,
    val quantity: Double,
    val leverage: Int,
    val netPnlUsd: Double,
    val exitReason: String,
    val openedAtMs: Long,
    val closedAtMs: Long
)

@Entity(tableName = "engine_logs")
data class EngineLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String,
    val message: String,
    val timestampMs: Long = System.currentTimeMillis()
)

@Dao
interface TradingDao {
    @Query("SELECT * FROM trade_records ORDER BY closedAtMs DESC LIMIT 100")
    fun observeRecentTrades(): Flow<List<TradeRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTrade(record: TradeRecordEntity)

    @Query("DELETE FROM trade_records")
    suspend fun clearTrades()

    @Query("SELECT * FROM engine_logs ORDER BY timestampMs DESC LIMIT 80")
    fun observeRecentLogs(): Flow<List<EngineLogEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertLog(log: EngineLogEntity)

    @Query("DELETE FROM engine_logs WHERE id NOT IN (SELECT id FROM engine_logs ORDER BY timestampMs DESC LIMIT 150)")
    suspend fun trimOldLogs()
}

@Database(
    entities = [TradeRecordEntity::class, EngineLogEntity::class],
    version = 1,
    exportSchema = false
)
abstract class TradingDatabase : RoomDatabase() {
    abstract fun tradingDao(): TradingDao

    companion object {
        @Volatile
        private var INSTANCE: TradingDatabase? = null

        fun getInstance(context: Context): TradingDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    TradingDatabase::class.java,
                    "apexflow_trading.db"
                ).build().also { INSTANCE = it }
            }
        }
    }
}
