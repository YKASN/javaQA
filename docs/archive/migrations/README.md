# 历史迁移来源

2026-10-30从backend/legacy-web-migrations与backend/legacy-python-migrations原地迁入，无重复副本，不被构建或Flyway执行。

- web/：已退休Web持久层的SQLite/PostgreSQL迁移及生成器元数据。
- python/：已退休Python持久层schema。

现用MySQL迁移仍在backend/src/main/resources/db/migration/mysql/；不能删除、重编号或用本目录覆盖现用迁移。这些小型SQL是数据沿革说明，保留它们不代表保留旧数据库运行环境。
