# 衡账 LedgerFlow 0.2.0

Java 21、Spring Boot、Spring Security、JDBC、MySQL 8.0 / H2。一个面向校招演示的多商户交易对账项目。支持按商户并行处理支付与退款流水，保留差异、复核记录和历史批次。数据全为模拟数据，系统不会发起任何资金操作。

本版可在多个应用实例间拆分同一商户的任务，按分片保留进度，再原子发布整个批次。本机双进程测试覆盖了 100 万个交易号、200 万行流水和中途停机接管。见[实测记录与复现步骤](VERIFICATION.md)。

## 先跑一次

从 GitHub 获取源码后，用 JDK 21 和 Maven 3.9 在项目根目录执行以下命令。第一条命令运行测试并生成可执行 JAR，第二条启动本地演示。

```sh
mvn clean verify
java -Xmx512m -jar target/ledgerflow-0.2.0.jar
```

看到 Started LedgerApp 后访问 [本机工作台](http://127.0.0.1:8097)。按 Ctrl+C 停止。演示数据保存在当前目录的 data 文件夹中。若服务已经运行，直接打开网页即可。

若要使用启动脚本或 Docker Compose，请将构建出的 `target/ledgerflow-0.2.0.jar` 复制到项目根目录并命名为 `ledgerflow.jar`。已包含该文件的离线包可直接双击 Windows 下的 `start-demo.cmd`。

默认模式只绑定 127.0.0.1，浏览器自动获得临时演示凭据，任何本机用户均可切换管理员或商户。只用模拟账单，勿反向代理演示端口。右上角商户下拉框切换管理视图，旁边的「切换」用于改用单个商户身份。

## 两分钟演示

1. 在 M01 搜索 `T000003-0`。本地 32.75 元，渠道 32.92 元，相差 17 分。点「查看详情」核查原始行。
2. 切到 M02，查同一交易号。本地 36.64 元，渠道缺单。填写「等待渠道补单」，提交复核。复核只记意见，差异仍存在。
3. 点「导入账单」和「导入补单样例」，再点「发起对账」。选择「已解决」查看该交易。处理历史保留首次发现、手工复核与补单解决三条事件。
4. 选择「历史批次 #2」和「渠道缺单」查看当时的差异。返回最新批次，切回 M01 并发起对账。虽然本次补单还补齐了 M01 的另一笔退款，M01 的 `T000003-0` 仍相差 17 分。
5. 重复导入相同补单，新增行应为零。打开「批次记录」查看分片进度、节点、工单事件与每批耗时。点击「金额不符」回到最新批次查看明细。小样本通常只有一片。

全流程跑完需要再次演示时，请在新目录解压并启动，或使用临时内存库。不要删除有用的账单。

```sh
java -jar ledgerflow.jar --server.port=18097 "--spring.datasource.url=jdbc:h2:mem:quick;MODE=MySQL"
```

## 在 IDEA 里开发

打开 pom.xml，项目 SDK 和 Maven 运行时都选择 JDK 21。入口为 `cn.ledgerflow.LedgerApp`。默认端口被占用时，可添加程序参数 `--server.port=18097` 并使用独立数据目录或上面的内存库。

```powershell
mvn clean verify
Copy-Item -LiteralPath target/ledgerflow-0.2.0.jar -Destination ledgerflow.jar -Force
```

先停止使用旧 JAR 的进程再覆盖。构建产物在 target 下，根目录 JAR 为随包提供的可执行副本，不提交到 Git。JaCoCo 行覆盖率门槛为 80%，报告在 target/site/jacoco/index.html。

## 录入规则

- 只接收固定六列的 UTF-8 CSV，可含 BOM。单批最多 50,000 行、8 MB，不支持带引号或转义的字段。模板见 src/main/resources/demo。
- 本地表头为 `merchant_id,order_id,txn_id,type,amount_fen,status`，渠道表头为 `row_id,merchant_id,txn_id,type,amount_fen,status`。
- 仅配置 M01 与 M02。标识符长度 1 至 48，首位大写字母或数字，之后可含下划线和短横线。金额为 1 至 12 位正整数，单位分，不带前导零。交易类型为 PAY 或 REFUND，状态为 SUCCESS 或 FAILED。
- 按商户和交易号匹配。每次部分退款有独立交易号。渠道中相同交易号的重复行不会叠加金额，保留各原始行。同一业务键出现不同渠道内容记为渠道冲突，需人工复核。
- 本地以交易号、渠道以原始行号标识一条输入，均按商户隔离。相同内容重传跳过，复用相同输入 ID 但内容不同会回滚整个文件。已写入的原始证据不可编辑。
- 每个有新增行的商户独立增加版本。导入与发起对账分开操作，上传含多个商户的账单后，需要分别为各商户发起任务。不要向演示库混入 full 样本，两个数据集复用部分渠道行号。

## 双节点

Docker 环境可复制 .env.example 为 .env，自行生成四个不同的随机密码，建议 32 位十六进制字符。不要将 .env 提交到版本库。运行 `docker compose up -d`，等待服务就绪后打开 [节点 A](http://127.0.0.1:18098) 或 [节点 B](http://127.0.0.1:18099)。账号分别为 admin、M01、M02。执行 `docker compose down` 停止，数据库卷保留。

也可以直接启动两个 Java 进程，各自设置环境变量 SPRING_PROFILES_ACTIVE=mysql、DB_URL、DB_USER、DB_PASSWORD、LEDGER_ADMIN_PASSWORD、LEDGER_M01_PASSWORD、LEDGER_M02_PASSWORD。两个实例使用同一独立空库与相同账号配置，通过 NODE_ID 和 SERVER_PORT 区分。DB_URL 使用 MySQL JDBC 地址，建议启用 rewriteBatchedStatements。初始化会在指定库创建表，请不要指向已有业务库。

MySQL 模式关闭演示登录和自动导入。接口使用 HTTP Basic 和 CSRF Cookie，仅限本机受控测试。部署到其他环境前需落实 HTTPS、正规账号与密钥管理、权限审计、依赖更新及数据保护。

### 启用 Kafka 和 Redis

在上述四个密码之外，再在 .env 设置独立的 REDIS_PASSWORD。使用以下命令启动完整演示环境。Kafka 单节点明文通信，Kafka 和 Redis 都没有映射宿主端口，仅用于隔离的演示网络。

```sh
docker compose -f compose.yaml -f compose.events.yaml up -d
docker compose -f compose.yaml -f compose.events.yaml ps
docker compose -f compose.yaml -f compose.events.yaml down
```

直接运行 Java 时，两个实例保持以下配置一致。不同数据库应使用不同主题及缓存前缀，避免复用旧消息和统计值。

| 环境变量 | 用途 |
| --- | --- |
| LEDGER_KAFKA、SPRING_KAFKA_BOOTSTRAP_SERVERS | 设为 true 并填写 Kafka 地址，默认使用本地投递 |
| LEDGER_TOPIC | 默认 ledgerflow.ticket.v1，建议提前建至少两个分区，消费组名为主题名加 .inbox |
| LEDGER_CACHE、SPRING_DATA_REDIS_HOST、SPRING_DATA_REDIS_PORT、SPRING_DATA_REDIS_PASSWORD | 设为 true 并配置 Redis，默认禁用缓存 |
| LEDGER_CACHE_PREFIX | 缓存命名空间，默认 ledgerflow |

从 0.1 升级前，先让旧任务完成，停止全部旧实例并备份数据库。启动时自动建新表，旧批次没有分片和事件记录，不做历史消息回放。不要混用两版工作节点。

## 服务设计

| 文件 | 用途 |
| --- | --- |
| Csv.java / Rules.java | 校验文件、判断缺单、冲突、类型、状态与金额差异 |
| Ledger.java | 导入、商户行锁、入队及带版本号的复核 |
| Partitions.java / Worker.java / Reconciler.java | 划分交易区间、领取任务、生成分片快照和工单变更 |
| Publication.java | 汇总所有已完成分片、应用工单变更并发布版本 |
| Outbox.java / EventTransport.java | 租约领取、投递确认、失败退避和收件去重 |
| Queries.java / SummaryCache.java | 历史快照、分页、原始证据和已发布批次的分类统计 |
| Security.java / Api.java | 身份认证、CSRF 与商户边界 |
| schema.sql | 主键、索引和初始化 |
| static | 无构建依赖的中文操作界面 |

1. 发起对账时锁定商户版本。按交易号划定左开右闭的区间，每片目标 4,000 行原始流水。同一交易的所有行归入同一片，因此实际行数可能更高。
2. 工作节点用 `SELECT ... FOR UPDATE SKIP LOCKED` 领取一片。快照、待发布工单及 DONE 标记在同一事务提交。进程中断后，未提交的片可被其他节点领取。执行异常回滚后标记 FAILED，修复原因后重新发起，仅重置失败片。
3. 全部分片完成后，任一节点都可在商户锁内合并工单、写审计和发件箱、汇总统计并切换 completed 版本。发布前查询仍显示上一版。发布事务中断后由后台轮询重试。
4. 工单状态变化与发件箱写入同一事务。投递器每批领取至多 100 条，租期 30 秒，在事务外等待确认。失败后间隔 1、2、4、8 秒重试，第五次失败进入 DEAD。管理员可在「批次记录」重试。Kafka 采用至少一次投递，收件表按商户、交易号和工单版本组成的事件 ID 去重。相同交易的版本可能乱序到达，收件表仅记收据。
5. Redis 只缓存已发布的分类统计，键包含商户号和完成版本，有效期 10 分钟。缓存不可用时回查数据库。工单、进度、投递状态始终查库。

每个商户同时只处理一个版本。导入按固定商户顺序加锁，复核使用状态与版本号条件更新。历史批次的工单状态是运行当时的快照，事件列表保留该版本期间的后续处理。待复核、已复核与已解决分别表示人工尚未处理、已记录意见和后续对账已经匹配。

每次对账仍需扫描全量交易并保留快照。单个交易号的极端重复、差异过多时的发布事务和深分页可能成为瓶颈。目前无自动归档、跨机高可用保障和真实支付渠道接入。

## HTTP 接口

接口前缀为 /api。id 为商户号，txn 为交易号。每次写请求前匿名 GET /api/access，携带返回的 Cookie 和 data.csrf 对应的 X-XSRF-TOKEN 请求头，并发送 Basic 认证。请求示例见 e2e/cluster.py。

| 请求 | 功能 |
| --- | --- |
| POST /import | 管理员使用 multipart 上传 file 和 kind，取值 LOCAL 或 CHANNEL |
| POST /{id}/runs | 管理员发起对账，重复请求不会生成第二次运行 |
| GET /{id}/board | 最新统计、分片进度 progress、累计投递状态 events 和最近 50 条批次记录 |
| POST /{id}/events/retry | 仅管理员可重排本商户的 DEAD 事件，返回重排数量 queued |
| GET /{id}/items | 支持 q、page、filter、rev。默认每页 10 条，rev 为 0 时使用最新版本 |
| GET /{id}/items/{txn} | 交易证据和处理历史，可指定 rev |
| POST /{id}/items/{txn}/review | 表单提交 version 与 note，竞争失败返回 409 |

## 复现验证

- `mvn clean verify` 运行分类、CSV、API、两套样本逐笔比对、并发复核和事务回滚测试。
- 在有 Node.js、Playwright 和 Chrome 的环境中启动上面的 18097 临时演示实例，执行 `node e2e/dashboard.cjs`。脚本会修改模拟数据，使用全新的演示库。
- 在两个连接同一空白 MySQL 测试库的节点上启动服务，当前终端设置同样的 LEDGER_ADMIN_PASSWORD 与 LEDGER_M01_PASSWORD，执行 `python e2e/cluster.py`。需要 Python 3.10 以上，默认端口 18098 和 18099，可用 PORT_A、PORT_B 覆盖。该测试会写入全量模拟数据。
- 本次本机验证结果见 [验证记录](VERIFICATION.md)。
