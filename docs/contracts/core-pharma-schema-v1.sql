-- =============================================================================
-- core-pharma-schema-v1.sql
-- 四层药理只读分片库契约 DDL（Stage 0 冻结，零业务样例数据）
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

-- 1. 分片包元数据
CREATE TABLE IF NOT EXISTS pack_meta (
    meta_key TEXT PRIMARY KEY NOT NULL,
    meta_value TEXT NOT NULL
);

-- 2. L1 活性成分层
CREATE TABLE IF NOT EXISTS active_moiety (
    moiety_id TEXT PRIMARY KEY NOT NULL,
    canonical_name_zh TEXT NOT NULL,
    canonical_name_en TEXT,
    atc_code TEXT,
    half_life_hours REAL,
    tmax_hours REAL,
    washout_hours REAL,
    cyp450_profile_json TEXT,
    contraindication_summary_zh TEXT
);

-- 3. L2 临床通用名与释放剂型层
CREATE TABLE IF NOT EXISTS clinical_drug_concept (
    concept_id TEXT PRIMARY KEY NOT NULL,
    generic_name_zh TEXT NOT NULL,
    generic_name_en TEXT,
    dosage_form TEXT NOT NULL,
    release_mechanism TEXT NOT NULL CHECK (release_mechanism IN ('IR', 'ER', 'EC', 'ODT', 'OTHER')),
    route TEXT NOT NULL,
    is_compound INTEGER NOT NULL DEFAULT 0 CHECK (is_compound IN (0, 1)),
    risk_banner_zh TEXT
);

-- 4. L1 <-> L2 复方组分映射表
CREATE TABLE IF NOT EXISTS concept_moiety_component (
    concept_id TEXT NOT NULL,
    moiety_id TEXT NOT NULL,
    strength_value REAL,
    strength_unit TEXT,
    sort_order INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (concept_id, moiety_id),
    FOREIGN KEY (concept_id) REFERENCES clinical_drug_concept(concept_id) ON DELETE CASCADE,
    FOREIGN KEY (moiety_id) REFERENCES active_moiety(moiety_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_cmc_moiety
    ON concept_moiety_component (moiety_id);

-- 5. L3 上市品种与国产/进口变种层
CREATE TABLE IF NOT EXISTS manufactured_product_variant (
    variant_id TEXT PRIMARY KEY NOT NULL,
    concept_id TEXT NOT NULL,
    brand_name_zh TEXT,
    manufacturer_zh TEXT,
    origin_type TEXT NOT NULL CHECK (origin_type IN ('DOMESTIC', 'IMPORTED', 'UNKNOWN')),
    approval_number TEXT,
    spec_label_zh TEXT NOT NULL,
    dose_unit_zh TEXT NOT NULL,
    units_per_pack REAL,
    FOREIGN KEY (concept_id) REFERENCES clinical_drug_concept(concept_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_mpv_concept
    ON manufactured_product_variant (concept_id);

CREATE INDEX IF NOT EXISTS idx_mpv_approval
    ON manufactured_product_variant (approval_number);

-- 6. L4 包装赋码映射层（20位追溯码前7位标识码 / 69码 / 进口药 GS1 GTIN）
CREATE TABLE IF NOT EXISTS package_code_mapping (
    code_type TEXT NOT NULL CHECK (code_type IN ('CN_7_PREFIX', 'EAN_13', 'GS1_GTIN')),
    code_prefix_or_gtin TEXT NOT NULL,
    variant_id TEXT NOT NULL,
    pack_quantity REAL,
    PRIMARY KEY (code_type, code_prefix_or_gtin),
    FOREIGN KEY (variant_id) REFERENCES manufactured_product_variant(variant_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pcm_variant
    ON package_code_mapping (variant_id);

-- 7. CYP450 与药效非指令性相互作用规则表
CREATE TABLE IF NOT EXISTS drug_interaction_rule (
    rule_id TEXT PRIMARY KEY NOT NULL,
    moiety_id_a TEXT NOT NULL,
    moiety_id_b TEXT NOT NULL,
    mechanism_type TEXT NOT NULL,
    severity_level TEXT NOT NULL,
    summary_zh TEXT NOT NULL,
    detail_zh TEXT,
    source_ref TEXT,
    FOREIGN KEY (moiety_id_a) REFERENCES active_moiety(moiety_id) ON DELETE CASCADE,
    FOREIGN KEY (moiety_id_b) REFERENCES active_moiety(moiety_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_dir_moiety_a
    ON drug_interaction_rule (moiety_id_a);

CREATE INDEX IF NOT EXISTS idx_dir_moiety_b
    ON drug_interaction_rule (moiety_id_b);

-- 8. 精神活性动力学桥接表（衔接既有时间轴与药代曲线）
CREATE TABLE IF NOT EXISTS psychoactive_profile (
    moiety_id TEXT PRIMARY KEY NOT NULL,
    psychonaut_substance_name TEXT,
    onset_hours REAL,
    peak_hours REAL,
    total_duration_hours REAL,
    bioavailability_fraction REAL,
    pk_role TEXT,
    active_metabolite_name TEXT,
    active_metabolite_half_life_hours REAL,
    notes_zh TEXT,
    FOREIGN KEY (moiety_id) REFERENCES active_moiety(moiety_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pp_substance_name
    ON psychoactive_profile (psychonaut_substance_name);

-- 9. 旧版 Substances.json 名称/中英文别名归一化索引表
CREATE TABLE IF NOT EXISTS legacy_name_alias (
    alias_normalized TEXT NOT NULL,
    target_type TEXT NOT NULL CHECK (target_type IN ('MOIETY', 'CONCEPT', 'VARIANT')),
    target_id TEXT NOT NULL,
    display_alias TEXT NOT NULL,
    locale TEXT NOT NULL DEFAULT 'zh',
    PRIMARY KEY (alias_normalized, target_type, target_id)
);

CREATE INDEX IF NOT EXISTS idx_lna_target
    ON legacy_name_alias (target_type, target_id);
