# user-service 模块说明（契约 v1.0）

端口 8101 · 库 `user_db` + Redis（可选）· 包名 `com.blog.user`

## 接口清单（docs/API-CONTRACTS.md user-service 一节，全部实现）

| 方法 | 路径 | 权限 | 说明 |
|---|---|---|---|
| POST | /api/v1/user/register | 公开 | `{username,password,nickname?}` → `{token, user:UserInfoDTO}`，用户名唯一（重复 40901），密码 BCrypt |
| POST | /api/v1/user/login | 公开 | `{username,password}` → `{token, user:UserInfoDTO}`；失败统一 40101"用户名或密码错误" |
| GET | /api/v1/user/me | [AUTH] | 读网关身份头 → UserInfoDTO；缺头 40101 |
| PUT | /api/v1/user/me | [AUTH] | `{nickname?,avatarUrl?,bio?}`，null 字段不更新 → UserInfoDTO |
| GET | /api/v1/user/{id} | 公开 | 公开资料（契约 DTO 无 password/email 字段）；不存在 40401 |
| GET | /api/v1/user/list | [ADMIN] | 分页 `?page&size&keyword`（username/nickname 模糊）→ PageResult\<UserInfoDTO\> |
| PUT | /api/v1/user/{id}/role | [ADMIN] | `{role}` 仅 USER/ADMIN，其他 40001 |
| GET | /internal/user/{id} | 内部Feign | → Result\<UserInfoDTO\>（对应 contract `UserClient.getById`）；不存在 40401 |
| GET | /internal/user/ids | 内部Feign | → Result\<List\<Long\>\> 全部未删除 USER 角色用户 id（对应 `UserClient.allUserIds`） |

- JWT：`JwtUtil.sign(uid, username, role, ${JWT_SECRET}, ${JWT_TTL_MINUTES:1440})`，HS256；本服务只签发，不解析。
- 鉴权：统一 `UserContext.require()/requireAdmin()`（common-core 自动装配的 `UserContextFilter` 从 X-User-* 头注入）；`/internal/**` 不做鉴权。
- 异常：由 common-core `GlobalExceptionHandler` 兜底，HTTP 状态 200 + `Result.code` 区分。

## curl 示例（开发环境直连 8101；生产走网关 8080，路径相同）

```bash
# 注册（公开）
curl -X POST http://localhost:8101/api/v1/user/register -H 'Content-Type: application/json' \
  -d '{"username":"neo","password":"neo123456","nickname":"Neo"}'
# => {"code":0,"message":"success","data":{"token":"eyJ...","user":{"id":2,...,"role":"USER"}}}

# 登录（预置管理员 admin，见下方"契约缺口"）
curl -X POST http://localhost:8101/api/v1/user/login -H 'Content-Type: application/json' \
  -d '{"username":"neo","password":"neo123456"}'

# 当前用户（需网关下发身份头）
curl http://localhost:8101/api/v1/user/me \
  -H 'X-User-Id: 2' -H 'X-Username: neo' -H 'X-User-Role: USER'

# 更新资料（null 字段不更新）
curl -X PUT http://localhost:8101/api/v1/user/me -H 'Content-Type: application/json' \
  -H 'X-User-Id: 2' -H 'X-Username: neo' -H 'X-User-Role: USER' \
  -d '{"nickname":"Neo2","bio":"hello"}'

# 公开资料
curl http://localhost:8101/api/v1/user/2

# 管理员用户列表（模糊搜索）
curl 'http://localhost:8101/api/v1/user/list?page=1&size=10&keyword=neo' \
  -H 'X-User-Id: 1' -H 'X-Username: admin' -H 'X-User-Role: ADMIN'

# 修改角色
curl -X PUT http://localhost:8101/api/v1/user/2/role -H 'Content-Type: application/json' \
  -H 'X-User-Id: 1' -H 'X-Username: admin' -H 'X-User-Role: ADMIN' -d '{"role":"ADMIN"}'

# 内部 Feign 接口（供 article/comment/notification/admin 服务经 Nacos 调用）
curl http://localhost:8101/internal/user/2
curl http://localhost:8101/internal/user/ids
```

## 环境变量（application.yml 全部 `${ENV_VAR:默认值}` 注入，无 bootstrap、不接 Nacos 配置中心）

| 变量 | 默认值 | 说明 |
|---|---|---|
| SERVER_PORT | 8101 | HTTP 端口 |
| NACOS_ADDR | 127.0.0.1:8848 | Nacos 注册中心（仅服务发现） |
| NACOS_DISCOVERY_ENABLED | true | 测试/本地可置 false |
| MYSQL_HOST / MYSQL_PORT | 127.0.0.1 / 3306 | MySQL 地址 |
| MYSQL_DB | user_db | 库名 |
| MYSQL_USERNAME / MYSQL_PASSWORD | root / root | 数据库凭据（按实际环境注入） |
| REDIS_HOST / REDIS_PORT | 127.0.0.1 / 6379 | Redis（仅登录失败限流，可整体降级） |
| REDIS_PASSWORD | （空） | Redis 密码 |
| JWT_SECRET | **必填，无默认值** | HS256 密钥，≥32 字节且禁用占位值，缺失/弱密钥启动期 fail-fast |
| JWT_TTL_MINUTES | 1440 | token 有效期（分钟） |

依赖中间件：MySQL 8.4（必须，表结构见 `docker/db/init/user_db.sql`）；Redis 7.2（可选，缺失自动降级）；Nacos（服务发现，缺注册失败不影响本地接口调试）。

## 实现备注与契约缺口（决策记录）

1. **【缺口】预置管理员密码哈希与文档不符**：`docker/db/init/user_db.sql` 注释称 admin/admin123，但用 BCrypt 实测该哈希（`$2a$10$N.ZOn9...`）对 `admin123` 及 admin/123456/admin@123/admin888 等 13 个常见候选均不匹配。该文件 Lead 专管未改动；**首次部署时请通过 user-service 正常注册用户、再用 SQL 覆盖其 role，或由 Lead 修正 SQL 中的哈希**。
2. **【依赖】user/pom.xml 新增两项**（均未写版本号，parent/BOM 已纳管）：
   - `blog-common-contract`：UserInfoDTO/UserClient 在 contract 模块，原 pom 未引入（需报 Lead 知悉）；
   - `com.h2database:h2`（test scope）：用于全上下文集成测试（H2 MySQL 兼容模式替代真实 MySQL）。
3. **【分页】未用 MyBatis-Plus 分页插件**：MP 3.5.9 将 `PaginationInnerInterceptor` 拆分到 `mybatis-plus-jsqlparser` 模块，parent dependencyManagement 未纳管、又禁止写版本号；故 `/user/list` 用 `selectCount + LIMIT offset,size` 手工分页（参数已数值化，无注入风险）。若 Lead 在 parent 纳管 `mybatis-plus-jsqlparser`，可换回插件。
4. **登录失败限流**：Redis key `login:fail:{username}`，15 分钟窗口内第 5 次失败起拒绝（40101"登录失败次数过多，请15分钟后再试"）。所有 Redis 读写 try-catch 降级，Redis 不可用不影响注册/登录/资料接口。限流拒绝码复用 40101（ErrorCode 禁止自造新码）。
5. **注册昵称缺省**为用户名；username 唯一键对已逻辑删除用户同样生效，insert 撞唯一键兜底转 40901。
6. **路径参数非数字**（如 GET /api/v1/user/abc）由 controller 局部 `@ExceptionHandler` 转 40001，避免落 50001。

## 测试（`mvn -pl user test` 全部通过，16 个）

- `UserServiceImplTest`（11 个，纯 Mockito，不连 MySQL/Redis/Nacos）：注册重名 40901、注册成功签发 token/角色 USER、登录成功 token 解析 uid/role、错密/用户不存在统一 40101 文案、限流达阈值不再查库、非法角色 40001、internal ids 只含 USER、internal 查不到 40401、updateMe 只更新非空字段。
- `UserApiIntegrationTest`（5 个，@SpringBootTest + H2 内存库 + MockMvc，禁用 Nacos）：注册-登录全流程、/me 缺头 40101 与带头读取、资料更新、/list 权限（40101/40301/ADMIN 通过 + keyword 模糊）、改角色后 /internal/user/ids 增减、/internal/user/{id} 200/40401、公开资料、@Valid 参数校验 40001。

> 提示：`mvn -pl user test` 依赖 parent 与两个 common 模块已 install 到本地仓库（本次已执行 `mvn -N install` 与 commons install）；任何环境用 `mvn -pl user -am test` 均可直接构建。

## 遗留项

- admin/admin123 种子密码问题待 Lead 修正（见缺口 1）。
- `mybatis-plus-jsqlparser` 是否纳入 parent 由 Lead 决定（见备注 3）。
- 登录限流阈值/窗口为常量（5 次/15 分钟），如需可配置再提环境变量化需求。
- 未实现"修改密码"接口（契约 v1.0 未定义，未自造）。
