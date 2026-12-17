# lspbox

GBox 自带 LSPatch 运行时能力的通用容器增强：运行时框架常驻 GBox，按配置动态加载模块；模块管理 APK 独立安装到 GBox 空间，通过共享配置文件与框架通信。

不针对任何具体应用，不含具体模块。

## 组成

- `framework/` — 运行时框架改造（常驻 GBox，动态加载）
- `manager/` — 模块管理 APK 源码（装进 GBox 空间，含内置更新）
- `FEASIBILITY.md` — 可行性评估

## 构建与更新

GitHub Actions 构建并发布 Release。首次从 GitHub 下载安装，后续通过 APK 内置更新（查 Releases、下载、覆盖安装）。
签名 key 固定（仓库 Secrets），覆盖安装不丢数据。
