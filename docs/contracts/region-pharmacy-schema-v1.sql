-- =============================================================================
-- region-pharmacy-schema-v1.sql
-- 城市药房只读分片包契约 DDL（Stage 0 冻结，零具体坐标/门店业务样例）
--
-- 打包与发布铁律（生成 .db 文件后、压缩 .gz 与签名 .sig 之前必须顺序执行）：
--   PRAGMA user_version = 1;
--   PRAGMA journal_mode = DELETE;
--   VACUUM;
-- 以确保客户端 SQLiteDatabase.OPEN_READONLY 打开时零 -wal/-shm 依赖。
-- =============================================================================

PRAGMA foreign_keys = ON;
PRAGMA user_version = 1;
PRAGMA journal_mode = DELETE;

-- 1. 城市分片包元数据（coordinate_crs 承载坐标系标识，如 'WGS84' / 'GCJ02'）
CREATE TABLE IF NOT EXISTS region_meta (
    region_code TEXT PRIMARY KEY NOT NULL,
    region_name_zh TEXT NOT NULL,
    coordinate_crs TEXT NOT NULL,
    snapshot_date TEXT NOT NULL,
    pack_version INTEGER NOT NULL
);

-- 2. 药房网点信息表
CREATE TABLE IF NOT EXISTS pharmacy_poi (
    pharmacy_id TEXT PRIMARY KEY NOT NULL,
    region_code TEXT NOT NULL,
    name_zh TEXT NOT NULL,
    address_zh TEXT NOT NULL,
    district_zh TEXT,
    latitude REAL NOT NULL,
    longitude REAL NOT NULL,
    coordinate_crs TEXT NOT NULL,
    is_medical_insurance INTEGER NOT NULL DEFAULT 0 CHECK (is_medical_insurance IN (0, 1)),
    is_24h INTEGER NOT NULL DEFAULT 0 CHECK (is_24h IN (0, 1)),
    phone TEXT,
    opening_hours_zh TEXT,
    snapshot_date TEXT NOT NULL,
    FOREIGN KEY (region_code) REFERENCES region_meta(region_code) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pharmacy_poi_region_lat_lng
    ON pharmacy_poi (region_code, latitude, longitude);

CREATE INDEX IF NOT EXISTS idx_pharmacy_poi_district
    ON pharmacy_poi (region_code, district_zh);

-- 3. 药房药品供给提示表
CREATE TABLE IF NOT EXISTS pharmacy_catalog_hint (
    pharmacy_id TEXT NOT NULL,
    concept_id TEXT NOT NULL,
    variant_id TEXT,
    availability_tag TEXT NOT NULL,
    last_verified_date TEXT,
    source_type TEXT NOT NULL,
    PRIMARY KEY (pharmacy_id, concept_id),
    FOREIGN KEY (pharmacy_id) REFERENCES pharmacy_poi(pharmacy_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pharmacy_hint_concept
    ON pharmacy_catalog_hint (concept_id);
