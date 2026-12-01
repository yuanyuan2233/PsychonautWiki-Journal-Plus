# 只读临床药理与城市药房分片库构建工具（v2）

本目录负责幂等构建与签名 `app/src/main/assets/pharma_packs/` 下的 v2 只读 SQLite 分片包：

1. `core-pharma-v2.db.gz`：严格遵循 `docs/contracts/core-pharma-schema-v2.sql` 的轻量核心临床药理只读库（以 L1 活性成分/代谢物 + L2 剂型级制剂 PK 与安全边界 + L4 相互作用 + 别名桥表为核心资产；L3 `manufactured_product_variant` 仅作可选兼容保留，不作为强门禁重资产）。
2. `region-cn-shanghai-v2.db.gz`：严格遵循 `docs/contracts/region-pharmacy-schema-v2.sql` 的上海市（`cn-shanghai`）20 条测试样例药房库，所有 `formulation_id` / `variant_id` 均经跨包一致性校验。
3. `manifest.json`：严格遵循 `docs/contracts/manifest-v1.schema.json` 的单文件 Ed25519 签名信封（强制 UTF-8 + LF；支持 `CORE_PHARMA`、`PHARMA_EXTENSION`、`PHARMA_OVERLAY`、`REGION_PHARMACY`、`OCR_MODEL`）。

## 运行方式

在仓库根目录执行（本地可复现 Demo 包必须显式声明 `--allow-demo-keys --reproducible-demo`）：

```bash
python tools/pharma_db/build_pharma_packs.py --allow-demo-keys --reproducible-demo --print-keys
```

生产发版签名必须通过环境变量或外部私钥文件注入（严禁使用内置 Demo 密钥）：

```bash
python tools/pharma_db/build_pharma_packs.py \
  --key-id prod-ed25519-primary-v1 \
  --private-key-file "$HOME/.ssh/journal_pharma_pack_prod_v1_ed25519.pem" \
  --out-dir work/pharma_packs_release
```

## 仓库体积纪律

- 仅 `core-pharma-v2.db.gz`（~41 KB）与 `region-cn-shanghai-v2.db.gz`（~6 KB）两份极小 Demo 基线包随仓库保留用于离线单测与冷启动兜底；
- 后续扩展包（如常用中成药自选包 `pharma-ext-tcm-common`、增量 `overlay` 或多城市药房包）一律输出至 `work/` 或外部国内直连托管源 / SAF 导入包，**严禁提交进 Git 仓库**。
