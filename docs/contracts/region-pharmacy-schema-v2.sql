-- =============================================================================
-- region-pharmacy-schema-v2.sql
-- 城市药房只读分片库契约 DDL v2（统一对齐 formulation_id / variant_id，零业务样例）
--
-- 打包与发布铁律（生成 .db 文件后、压缩 .gz 与签名之前必须顺序执行）：
--   PRAGMA user_version = 2;
--   PRAGMA journal_mode = DELETE;
--   VACUUM;
-- 以确保客户端 SQLiteDatabase.OPEN_READONLY 打开时零 -wal/-shm 依赖。
-- =============================================================================

PRAGMA foreign_keys = ON;
PRAGMA user_version = 2;
PRAGMA journal_mode = DELETE;

-- 1. 分片包元数据
CREATE TABLE IF NOT EXISTS pack_meta (
    meta_key TEXT PRIMARY KEY NOT NULL,
    meta_value TEXT NOT NULL
);

-- 2. 药房网点表
CREATE TABLE IF NOT EXISTS pharmacy_poi (
    pharmacy_id TEXT PRIMARY KEY NOT NULL,
    city_code TEXT NOT NULL,
    name TEXT NOT NULL,
    address TEXT NOT NULL,
    district TEXT,
    lat REAL NOT NULL,
    lng REAL NOT NULL,
    coord_crs TEXT NOT NULL DEFAULT 'WGS84'
        CHECK (coord_crs IN ('WGS84', 'GCJ02', 'UNKNOWN')),
    is_med_insurance INTEGER NOT NULL DEFAULT 0 CHECK (is_med_insurance IN (0, 1)),
    is_24h INTEGER NOT NULL DEFAULT 0 CHECK (is_24h IN (0, 1)),
    phone TEXT,
    open_hours TEXT,
    snapshot_date TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_poi_city_coord
    ON pharmacy_poi (city_code, lat, lng);

CREATE INDEX IF NOT EXISTS idx_poi_city_district
    ON pharmacy_poi (city_code, district);

-- 3. 药房在售品种快照表（外键仅指向同库 pharmacy_poi，formulation_id/variant_id 软引用核心药理库）
CREATE TABLE IF NOT EXISTS pharmacy_product_snapshot (
    pharmacy_id TEXT NOT NULL,
    formulation_id TEXT NOT NULL,
    variant_id TEXT,
    ref_price_cents INTEGER,
    stock_status TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (stock_status IN ('IN_STOCK', 'OUT_OF_STOCK', 'PRESCRIPTION_ONLY', 'CONTROLLED', 'UNKNOWN')),
    snapshot_date TEXT NOT NULL,
    PRIMARY KEY (pharmacy_id, formulation_id),
    FOREIGN KEY (pharmacy_id) REFERENCES pharmacy_poi(pharmacy_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pps_formulation
    ON pharmacy_product_snapshot (formulation_id);
