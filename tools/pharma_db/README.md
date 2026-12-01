# 只读临床药理与城市药房分片库构建工具（v2）

本目录负责幂等构建与签名 `app/src/main/assets/pharma_packs/` 下的 v2 只读 SQLite 分片包：

1. `core-pharma-v2.db.gz`：严格遵循 `docs/contracts/core-pharma-schema-v2.sql` 的四层临床药理只读库（21 个活性成分、8 条活性/毒性代谢物含解耦 `fm` 与 `potency_weight`、20 个剂型级临床制剂覆盖 1/2 室与 `IR`/`ER`/`CR`/`EC`/`DEPOT`、20 个国产/进口上市品种与国药准字归一化索引、20 位流转码前 7 位/69 码/GS1 GTIN 映射、8 条 L4 成分与药理类相互作用规则，以及基于 `Substances.json` 自动桥接的 `legacy_name_alias`）。
2. `region-cn-shanghai-v2.db.gz`：严格遵循 `docs/contracts/region-pharmacy-schema-v2.sql` 的上海市（`cn-shanghai`）20 条测试样例药房库，所有 `formulation_id` / `variant_id` 均经跨包一致性校验。
3. `manifest.json`：严格遵循 `docs/contracts/manifest-v1.schema.json` 的单文件 Ed25519 签名信封（强制 UTF-8 + LF）。

## 运行方式

在仓库根目录执行：

```bash
python tools/pharma_db/build_pharma_packs.py --print-keys
```

> 说明：脚本内嵌的两组确定性 Ed25519 密钥对（`demo-ed25519-primary-v1` / `demo-ed25519-backup-v1`）**仅限本地 Demo 与单元测试**，严禁用于生产签名。
