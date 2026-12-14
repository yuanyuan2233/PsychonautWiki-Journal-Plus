-- =============================================================================
-- core-pharma-schema-v2.sql
-- 四层临床药理只读分片库契约 DDL v2（Stage 0 重构冻结，零业务样例数据）
--
-- 设计原则：
--   1. 以临床药代动力学（对标 LAPKB/pharmsol 1/2/3 室解析模型 + ODE 串联代谢物）为唯一核心；
--   2. 彻底废除 PsychonautWiki 五段式核心存储表，旧名称通过 legacy_name_alias 桥接；
--   3. 剂型级 PK 参数（IR/ER/CR/EC/ODT/DEPOT）与临床安全边界下沉至 L2 clinical_formulation；
--   4. L3 以国药准字/进口注册证号（approval_number_normalized）为药盒 OCR 首要匹配键，
--      同时保留 package_code_mapping 作为辅助条码通道。
--
-- 打包与发布铁律（生成 .db 文件后、压缩 .gz 与签名 .sig 之前必须顺序执行）：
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

-- 2. L1 活性成分层（基础药理、分类、靶点、结构化 CYP450 图谱、孕哺/肝肾警示）
CREATE TABLE IF NOT EXISTS active_moiety (
    moiety_id TEXT PRIMARY KEY NOT NULL,
    canonical_name_zh TEXT NOT NULL,
    canonical_name_en TEXT,
    inn_name TEXT,
    atc_code TEXT,
    pharma_class_codes_json TEXT NOT NULL DEFAULT '[]',
    receptor_profile_json TEXT NOT NULL DEFAULT '[]',
    cyp450_profile_json TEXT NOT NULL DEFAULT '{}',
    reference_half_life_hours REAL,
    default_washout_hours REAL,
    pregnancy_lactation_warning_zh TEXT,
    hepatic_renal_warning_zh TEXT,
    contraindication_summary_zh TEXT,
    pregnancy_lactation_warning_en TEXT,
    hepatic_renal_warning_en TEXT,
    contraindication_summary_en TEXT,
    deprecated_at INTEGER,
    replaced_by_id TEXT
);

CREATE INDEX IF NOT EXISTS idx_am_atc
    ON active_moiety (atc_code);

-- 3. L1 子表：活性代谢物级联表（支持单药多条活性代谢物串联室模型）
CREATE TABLE IF NOT EXISTS active_metabolite (
    metabolite_id TEXT PRIMARY KEY NOT NULL,
    parent_moiety_id TEXT NOT NULL,
    name_zh TEXT NOT NULL,
    name_en TEXT,
    pathway_enzyme TEXT,
    formation_fraction REAL NOT NULL DEFAULT 1.0,
    half_life_hours REAL NOT NULL,
    tmax_hours REAL,
    exposure_ratio REAL NOT NULL DEFAULT 1.0,
    potency_weight REAL,
    pharmacological_role TEXT NOT NULL DEFAULT 'ACTIVE_METABOLITE'
        CHECK (pharmacological_role IN ('ACTIVE_METABOLITE', 'PRODRUG_ACTIVE', 'TOXIC_METABOLITE')),
    FOREIGN KEY (parent_moiety_id) REFERENCES active_moiety(moiety_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_amet_parent
    ON active_metabolite (parent_moiety_id);

-- 4. L2 临床制剂与剂型级药理层（承载剂型级 PK 参数、1/2/3 室微常数与临床安全边界）
CREATE TABLE IF NOT EXISTS clinical_formulation (
    formulation_id TEXT PRIMARY KEY NOT NULL,
    generic_name_zh TEXT NOT NULL,
    generic_name_en TEXT,
    dosage_form TEXT NOT NULL,
    release_mechanism TEXT NOT NULL
        CHECK (release_mechanism IN ('IR', 'ER', 'CR', 'EC', 'ODT', 'DEPOT', 'OTHER')),
    route TEXT NOT NULL,
    is_compound INTEGER NOT NULL DEFAULT 0 CHECK (is_compound IN (0, 1)),

    -- 房室模型结构与剂型级 PK 参数（直接对齐 LAPKB/pharmsol 1/2/3 室解析核）
    compartment_count INTEGER NOT NULL DEFAULT 1 CHECK (compartment_count IN (1, 2, 3)),
    half_life_hours REAL,
    tmax_hours REAL,
    ka_hours_inv REAL,
    ke_hours_inv REAL,
    kcp_hours_inv REAL,
    kpc_hours_inv REAL,
    k13_hours_inv REAL,
    k31_hours_inv REAL,
    clearance_l_per_h REAL,
    vd_central_l REAL,
    lag_time_hours REAL NOT NULL DEFAULT 0.0,
    release_duration_hours REAL NOT NULL DEFAULT 0.0,
    bioavailability_fraction REAL,
    food_effect TEXT NOT NULL DEFAULT 'UNKNOWN'
        CHECK (food_effect IN ('NONE', 'TAKE_WITH_FOOD', 'EMPTY_STOMACH', 'HIGH_FAT_INCREASES', 'UNKNOWN')),
    pk_role TEXT NOT NULL DEFAULT 'STANDARD'
        CHECK (pk_role IN ('STANDARD', 'PRODRUG', 'EXTENDED_RELEASE', 'DEPOT_FLIP_FLOP', 'IRREVERSIBLE_INHIBITOR', 'ZERO_ORDER')),

    -- 临床安全边界（供记忆状态机与复方 24h 累计守卫使用，均为非指令性参考）
    max_single_dose_mg REAL,
    max_daily_dose_mg REAL,
    min_interval_hours REAL,

    risk_banner_zh TEXT,
    risk_banner_en TEXT,
    deprecated_at INTEGER,
    replaced_by_id TEXT
);

CREATE INDEX IF NOT EXISTS idx_cf_generic_zh
    ON clinical_formulation (generic_name_zh);

CREATE INDEX IF NOT EXISTS idx_cf_route_release
    ON clinical_formulation (route, release_mechanism);

-- 5. L1 <-> L2 复方组分映射表（统一折算 mg 当量便于跨复方累计核算）
CREATE TABLE IF NOT EXISTS formulation_component (
    formulation_id TEXT NOT NULL,
    moiety_id TEXT NOT NULL,
    strength_value REAL,
    strength_unit TEXT,
    strength_mg_equivalent REAL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (formulation_id, moiety_id),
    FOREIGN KEY (formulation_id) REFERENCES clinical_formulation(formulation_id) ON DELETE CASCADE,
    FOREIGN KEY (moiety_id) REFERENCES active_moiety(moiety_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_fc_moiety
    ON formulation_component (moiety_id);

-- 6. L3 上市品种与国产/进口变种层（以国药准字/注册证号为核心 OCR 匹配键）
CREATE TABLE IF NOT EXISTS manufactured_product_variant (
    variant_id TEXT PRIMARY KEY NOT NULL,
    formulation_id TEXT NOT NULL,
    brand_name_zh TEXT,
    manufacturer_zh TEXT,
    origin_type TEXT NOT NULL CHECK (origin_type IN ('DOMESTIC', 'IMPORTED', 'UNKNOWN')),
    approval_number TEXT,
    approval_number_normalized TEXT,
    insurance_code_prefix TEXT,
    spec_label_zh TEXT NOT NULL,
    quantity_unit_zh TEXT NOT NULL,
    units_per_pack REAL,
    strength_per_unit REAL,
    strength_unit TEXT,
    brand_name_en TEXT,
    manufacturer_en TEXT,
    spec_label_en TEXT,
    quantity_unit_en TEXT,
    deprecated_at INTEGER,
    replaced_by_id TEXT,
    FOREIGN KEY (formulation_id) REFERENCES clinical_formulation(formulation_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_mpv_formulation
    ON manufactured_product_variant (formulation_id);

CREATE INDEX IF NOT EXISTS idx_mpv_approval_norm
    ON manufactured_product_variant (approval_number_normalized);

CREATE INDEX IF NOT EXISTS idx_mpv_brand
    ON manufactured_product_variant (brand_name_zh);

-- 7. 辅助条码映射表（兼容 20 位追溯码前 7 位标识码 / 69 码 / 进口药 GS1 GTIN / NDC / JAN）
CREATE TABLE IF NOT EXISTS package_code_mapping (
    code_type TEXT NOT NULL CHECK (code_type IN ('CN_7_PREFIX', 'EAN_13', 'GS1_GTIN', 'NDC', 'JAN')),
    code_prefix_or_gtin TEXT NOT NULL,
    variant_id TEXT NOT NULL,
    pack_quantity REAL,
    PRIMARY KEY (code_type, code_prefix_or_gtin),
    FOREIGN KEY (variant_id) REFERENCES manufactured_product_variant(variant_id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_pcm_variant
    ON package_code_mapping (variant_id);

-- 8. L4 临床相互作用规则表（支持成分x成分、药理类x成分、药理类xCYP底物 + PK 动态乘子）
CREATE TABLE IF NOT EXISTS drug_interaction_rule (
    rule_id TEXT PRIMARY KEY NOT NULL,
    subject_type TEXT NOT NULL CHECK (subject_type IN ('MOIETY', 'PHARMA_CLASS', 'CYP_SUBSTRATE')),
    subject_id TEXT NOT NULL,
    object_type TEXT NOT NULL CHECK (object_type IN ('MOIETY', 'PHARMA_CLASS', 'CYP_SUBSTRATE')),
    object_id TEXT NOT NULL,
    mechanism_type TEXT NOT NULL
        CHECK (mechanism_type IN (
            'PK_CYP_INHIBITION',
            'PK_CYP_INDUCTION',
            'PK_NON_CYP_INHIBITION',
            'PK_NON_CYP_INDUCTION',
            'PK_PRODRUG_BLOCK',
            'PD_SEROTONERGIC',
            'PD_CNS_DEPRESSION',
            'PD_QT_PROLONGATION',
            'PD_BLEEDING',
            'OTHER'
        )),
    enzyme_code TEXT,
    half_life_multiplier REAL,
    active_metabolite_multiplier REAL,
    is_prodrug_blocked INTEGER NOT NULL DEFAULT 0 CHECK (is_prodrug_blocked IN (0, 1)),
    severity_level TEXT NOT NULL CHECK (severity_level IN ('INFO', 'CAUTION', 'UNSAFE', 'DANGEROUS')),
    summary_zh TEXT NOT NULL,
    detail_zh TEXT,
    summary_en TEXT,
    detail_en TEXT,
    source_ref TEXT,
    subject_route TEXT
);

CREATE INDEX IF NOT EXISTS idx_dir_subject
    ON drug_interaction_rule (subject_type, subject_id);

CREATE INDEX IF NOT EXISTS idx_dir_object
    ON drug_interaction_rule (object_type, object_id);

-- 9. 旧版 Substances.json 名称/中英文别名归一化桥表
CREATE TABLE IF NOT EXISTS legacy_name_alias (
    alias_normalized TEXT NOT NULL,
    target_type TEXT NOT NULL CHECK (target_type IN ('MOIETY', 'FORMULATION', 'VARIANT')),
    target_id TEXT NOT NULL,
    display_alias TEXT NOT NULL,
    locale TEXT NOT NULL DEFAULT 'zh',
    PRIMARY KEY (alias_normalized, target_type, target_id)
);

CREATE INDEX IF NOT EXISTS idx_lna_target
    ON legacy_name_alias (target_type, target_id);
