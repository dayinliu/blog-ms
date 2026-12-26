# media-service（媒体服务 · 契约 v1.0）

端口 **8106** · 库 `media_db` + MinIO · 包名 `com.blog.media` · 注册名 `media-service`

依赖中间件：MySQL 8.4（media_db 元数据）、MinIO（对象存储，bucket `blog-media` 匿名只读）、Nacos（服务注册）。无 MQ、无 Feign。

## 接口清单（前缀 /api/v1/media，全部 [ADMIN]，service 层 `UserContext.requireAdmin()` 校验：未登录 40101、非 ADMIN 40301）

| 方法 | 路径 | 说明 |
|---|---|---|
| POST | /api/v1/media/upload | multipart `file`；白名单 jpg/jpeg/png/webp/gif + Content-Type 仅 image/jpeg、image/png、image/webp、image/gif + ≤5MB（违规 40001）→ MediaDTO |
| GET | /api/v1/media/list | `?page&size`（默认 1/10，size≤100）时间倒序 → PageResult&lt;MediaDTO&gt; |
| DELETE | /api/v1/media/{id} | 删 MinIO 对象 + 删库记录；不存在 40401 |

`MediaDTO = {id, url, objectKey, originalName, contentType, size, uploaderId, createdAt}`。

## 上传与对象存储

- **校验顺序**：ADMIN → 非空 → 后缀白名单 → ≤5MB → Content-Type 白名单，违规一律 40001（`spring.servlet.multipart` 上限另设 6MB/10MB 仅兜底防超大请求）。
- **objectKey**：`yyyy/MM/{uuid无连缀}.{ext}`，落库唯一（uk_object_key）。
- **URL**：`MINIO_PUBLIC_URL` 优先（去尾部 /），留空回退 `MINIO_ENDPOINT + "/" + MINIO_BUCKET`。
- **bucket 初始化**（`MediaBucketInitializer`，ApplicationRunner）：启动时 `bucketExists` → 不存在则 `makeBucket` + 设置匿名公开读策略（仅 `s3:GetObject`）；已存在跳过。**MinIO 暂不可达仅告警、不阻断启动**（单测为纯 Mockito，不经过该类）。
- **删除顺序**：先删 MinIO 对象再删库记录；MinIO 失败整体失败（50001）库记录保留可重试；对象在 MinIO 已不存在时 removeObject 幂等成功。

## 单测（19 个，纯 Mockito，不连 MySQL/MinIO/Nacos）

- `MediaServiceImplTest`（15）：后缀/无后缀/Content-Type/空文件/超 5MB 校验 40001、非 ADMIN 上传 40301、正常上传（PutObjectArgs bucket 校验、objectKey 唯一性、URL 拼接、上传人、re-select 组装 DTO）、publicUrl 留空回退 endpoint+bucket、MinIO 上传失败 50001 不落库、分页列表映射、列表/删除非 ADMIN 40301、删除 40401、删除先对象后记录、MinIO 删除失败 50001 记录保留。
- `MediaBucketInitializerTest`（4）：bucket 已存在跳过、不存在则建桶+设策略、MinIO 不可达容错不阻断启动、策略 JSON 仅含 s3:GetObject 与目标 bucket。

```bash
mvn -B -pl notification,media -am test   # 21+19 全绿，退出码 0
```

## curl 示例（经 Gateway，本地 http://localhost:8080）

```bash
# 上传（Gateway 校验 JWT 后下发 X-User-*，ADMIN）
curl -X POST http://localhost:8080/api/v1/media/upload \
  -H "Authorization: Bearer <token>" -F "file=@/path/pic.png"

# 列表 / 删除
curl "http://localhost:8080/api/v1/media/list?page=1&size=10" -H "Authorization: Bearer <token>"
curl -X DELETE http://localhost:8080/api/v1/media/1 -H "Authorization: Bearer <token>"
```

## 环境变量（application.yml 全部 `${ENV_VAR:默认}` 注入）

| 变量 | 默认值 | 说明 |
|---|---|---|
| MYSQL_HOST / MYSQL_PORT | 127.0.0.1 / 3306 | MySQL 地址 |
| MYSQL_DB | media_db | 库名 |
| MYSQL_USER / MYSQL_PASSWORD | root / root | 凭据 |
| MINIO_ENDPOINT | http://127.0.0.1:9000 | MinIO S3 API（K8s：http://minio.blog:9000） |
| MINIO_ACCESS_KEY / MINIO_SECRET_KEY | minioadmin / minioadmin | MinIO 凭据 |
| MINIO_BUCKET | blog-media | bucket 名（启动自动创建+匿名只读） |
| MINIO_PUBLIC_URL | 空 | 对象公开 URL 前缀；空则 endpoint+bucket 拼接 |
| NACOS_ADDR | 127.0.0.1:8848 | 注册中心（不接配置中心） |

K8s 注入键名与 ARCHITECTURE.md 第 7 节一致（NACOS_ADDR/MYSQL_HOST/MINIO_ENDPOINT）。

## 契约缺口与决策（报 Lead 备案）

1. **pom 缺 `blog-common-contract` 依赖**：MediaDTO 在 contract 模块，已在 media/pom.xml 补充（version 由父 pom 管理，未写版本号；先例同 article）。
2. **分页未用 PaginationInnerInterceptor**：MP 3.5.9 起该拦截器在独立构件 mybatis-plus-jsqlparser，父 pom 未管理且禁止自写版本号，故用 Mapper 自定义 `LIMIT/OFFSET` + COUNT SQL（与 article 模块一致）。
3. **上传校验含 Content-Type 白名单**：指令明确"白名单后缀与 Content-Type"；jpg/jpeg 统一映射 image/jpeg，浏览器直传的合法 MIME 均覆盖。
4. **multipart 上限 6MB/10MB**：若按 5MB 设置，>5MB 请求会在 Spring multipart 解析层被拒（50001 而非 40001）；放宽到 6MB 让业务层校验接管，保证违规返回 40001。
5. **bucket 初始化用 ApplicationRunner 且容错**：MinIO 暂不可达仅告警不阻断启动（契约要求"不影响单测与 MinIO 暂不可达时的容错"）；恢复后重启补建。策略仅放行 s3:GetObject，写仍需凭据。
6. **删除先 MinIO 后 DB**：MinIO 失败→50001 且库记录保留（可重试，状态一致）；反之"先 DB 后 MinIO"会留下孤儿对象且无法重试入口。
7. **错误码经 GlobalExceptionHandler 统一 HTTP 200 + Result.code**（common-core 既有行为）。
8. **MaxUploadSizeExceededException 落 50001**：common 的 GlobalExceptionHandler 兜底分支（common 不可改）；6MB 内的业务违规已由 40001 覆盖，仅 >6MB 请求会触发此兜底。

## 遗留项

1. **上传"MinIO 成功但 DB 插入失败"会留下孤儿对象**：极低概率；未引入补偿任务（超出"简单实现"范围）。清理可人工按 uk_object_key 比对。
2. **无文件类型魔数（magic number）校验**：伪造扩展名的非图片文件可上传成功；契约仅要求后缀+Content-Type 白名单，未要求内容嗅探。
3. **media_db 尚无 Dockerfile/k8s 清单**：属后续 wave 的交付物，本模块未创建（严禁越界）。
4. **匿名只读策略对整个 bucket 生效**：与契约"blog-media 公开读"一致；如需私有前缀（如 /private/）由 Lead 增补契约。
