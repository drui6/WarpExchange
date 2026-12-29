# WarpExchange

一个用 Java 25 + Spring Boot 3.5 实现的教学型加密货币交易所后端：支持注册登录、充值、限价下单、撮合、撤单、资产冻结清算、K 线与最近成交行情推送。

系统按职责拆成独立进程：**API、定序、交易引擎、行情、推送、静态 UI** 各自独立启动，进程之间用 HTTP 查询、Kafka 事件流和 Redis 快照/发布订阅衔接；所有写操作先经过定序进程落库并发 Kafka，交易引擎作为确定性状态机消费事件维护账本，重启时从事件表重放恢复。前端独立项目位于同级目录 `../WarpExchangeUi`（Vue 3 + TypeScript + Vite + Element Plus + ECharts）。

## 架构

```
                     写请求（充值 / 下单 / 撤单）
浏览器 / 前端 ──HTTP──▶ api :8081 ──RestClient──▶ sequencer :8085 ──▶ MySQL sequenced_events
   │                        │                          │
   │ 读请求（资产/订单/盘口）  │                          └─Kafka──▶ sequenced-events（1 分区，key=sequenceId）
   │                        ▼                                              │
   └───────────────────▶ engine :8082 ◀────────────────────────────────────┘
                            │  （消费事件，去重/查漏，撮合清算，发通知）
                            ├─Kafka──▶ trade-events（成交事件）
                            ├─Kafka──▶ processed-events（已处理通知）
                            ▼
                        quotation :8083 ◀── 消费 trade-events 重建 K 线 / 消费 processed-events 刷新快照
                            │  写 Redis market:snapshot，PUBLISH market-updated
                            ▼
                         push :8084 ──WebSocket ws://localhost:8084/ws/market──▶ 浏览器 / 前端
```

- **API 只做鉴权、校验与转发**：不持有交易引擎，不直接写账本。
- **定序进程串行发号**：写请求在定序进程内依次分配 `sequenceId`、写 `sequenced_events` 表、同步发 Kafka `sequenced-events`，三者都成功才返回受理。
- **引擎是确定性状态机**：相同事件序列必然得到相同状态；事件处理完、发布通知后再手动提交 Kafka 偏移量。
- **quotation 与 push 解耦**：行情计算结果放 Redis 快照，push 进程订阅 Redis 频道广播给 WebSocket 客户端。

## 模块

| 模块 | 端口 | 职责 |
| --- | --- | --- |
| `common` | — | 公共模型：`AssetType`、`Direction`、`OrderStatus`、`OrderEntity`、`AssetEntity`，事件记录 `SequencedEvent`、`TradeEvent`、`ProcessedEvent` |
| `sequencer` | 8085 | 定序系统：全局发号、事件落库 `sequenced_events`、发布 `sequenced-events` 主题 |
| `trading-engine` | 8082 | 交易引擎：启动重放事件表 + 实时消费 Kafka；资产、订单、撮合、清算；对外提供 `/internal` 只读查询 |
| `api` | 8081 | 对外 REST API：注册登录（token 存 Redis）、参数校验、写请求转发定序、查询转发引擎、读 Redis 行情快照 |
| `quotation` | 8083 | 行情系统：消费成交聚合四周期 K 线、记录最近 50 笔成交、组装快照写 Redis 并通知频道 |
| `push` | 8084 | 推送系统：订阅 `market-updated`，通过 WebSocket 向页面广播全量快照 |
| `ui` | 8080 | 旧版静态页面（`ui/src/main/resources/static/index.html`），可直接打开使用；新前端在 `../WarpExchangeUi` |

## 技术栈与依赖

- Java 25、Maven 3.9+、Spring Boot 3.5.16（Spring Web / Spring Data Redis / Spring Kafka / JDBC）
- MySQL 8.1（`127.0.0.1:3306`，库 `warp_exchange`，账号 `warp`，密码见各模块 `application.yml`）
- Redis（`localhost:6379`）：登录 token、行情快照 `market:snapshot`、频道 `market-updated`
- Kafka 4.4（KRaft 单节点，`localhost:9092`）：主题 `sequenced-events`、`trade-events`、`processed-events`
- 前端（独立仓库 `../WarpExchangeUi`）：Vue 3、TypeScript、Vite、Element Plus、ECharts、Pinia、Vue Router、Axios

## 快速开始

### 1. 准备 MySQL

```sql
CREATE DATABASE IF NOT EXISTS warp_exchange DEFAULT CHARSET utf8mb4;
CREATE USER IF NOT EXISTS 'warp'@'localhost' IDENTIFIED BY '<见 application.yml>';
CREATE USER IF NOT EXISTS 'warp'@'127.0.0.1' IDENTIFIED BY '<见 application.yml>';
GRANT ALL PRIVILEGES ON warp_exchange.* TO 'warp'@'localhost';
GRANT ALL PRIVILEGES ON warp_exchange.* TO 'warp'@'127.0.0.1';
FLUSH PRIVILEGES;
```

表结构无需手工建：`api` 启动执行 `api/src/main/resources/schema.sql` 建 `users`，`sequencer` 启动执行 `sequencer/src/main/resources/schema.sql` 建 `sequenced_events`（均为 `CREATE TABLE IF NOT EXISTS`）。

### 2. 启动 Redis 与 Kafka

本机绿色版路径示例（按实际安装位置调整）：

```bat
D:\redis\RedisService.exe -c D:\redis\redis.conf
set KAFKA_HEAP_OPTS=-Xmx1G -Xms1G
D:\kafka-4.4\bin\windows\kafka-server-start.bat D:\kafka-4.4\config\server.properties
```

首次使用需创建三个主题（均为 1 分区、1 副本，单分区保证全局有序）：

```bat
D:\kafka-4.4\bin\windows\kafka-topics.bat --bootstrap-server localhost:9092 --create --topic sequenced-events --partitions 1 --replication-factor 1
D:\kafka-4.4\bin\windows\kafka-topics.bat --bootstrap-server localhost:9092 --create --topic trade-events --partitions 1 --replication-factor 1
D:\kafka-4.4\bin\windows\kafka-topics.bat --bootstrap-server localhost:9092 --create --topic processed-events --partitions 1 --replication-factor 1
```

### 3. 编译与测试

```bash
mvn clean test          # 全量单元测试
mvn clean install       # 编译并安装所有模块
```

> 需要 `JAVA_HOME` 指向 JDK 25，`mvn` 在 `PATH` 中。

### 4. 启动服务

仓库根目录提供 `start-all.bat`（按本机路径写死了 JDK、Maven、Redis、Kafka 位置，换机器需修改）：先启动 Redis 和 Kafka，等待 8 秒后依次在独立窗口启动 sequencer、trading-engine、api、quotation、push、ui。MySQL 是 Windows 系统服务，不在脚本内启动。

也可以手动按顺序启动（先基础设施与引擎，再 API 与行情推送）：

```bash
mvn -pl sequencer spring-boot:run
mvn -pl trading-engine spring-boot:run
mvn -pl api spring-boot:run
mvn -pl quotation spring-boot:run
mvn -pl push spring-boot:run
mvn -pl ui spring-boot:run
```

启动顺序说明：引擎启动时从 `sequenced_events` 全量重放历史事件重建状态，再从 Kafka 消费增量；quotation 使用随机消费组从头重放 `trade-events` 重建 K 线与最近成交；push 启动后从 Redis 读取快照。引擎/行情刚启动时消费者 rebalance 可能需要十几秒。

### 5. 启动前端（可选）

```bash
cd ../WarpExchangeUi
npm install
npm run dev
```

打开 `http://localhost:5173`（**请使用 localhost，不要用 127.0.0.1**，push 的 WebSocket 来源白名单为 `http://localhost:8080` 与 `http://localhost:5173`）。Vite 将 `/api` 代理到 `http://localhost:8081` 并在代理层去掉 `Origin` 头；行情 WebSocket 直连 `ws://localhost:8084/ws/market`。生产构建 `npm run build` 的 `dist/` 可拷入 `ui/src/main/resources/static/` 由 8080 托管。

### 6. 模拟交易机器人（可选）

根目录 `warp-simulator.py` 会注册一批机器人账号、充值并随机下单撮合，让盘口、K 线、最近成交持续变化，便于观察页面动态效果：

```bash
python warp-simulator.py        # 默认 3000 轮
python warp-simulator.py 500    # 指定轮数
```

前提是所有后端服务、Kafka、MySQL、Redis 已运行。

## 端口一览

| 端口 | 进程 | 说明 |
| --- | --- | --- |
| 8081 | api | 对外 REST API |
| 8082 | trading-engine | 引擎内部查询接口，仅供 API 调用 |
| 8083 | quotation | 行情进程（仅健康检查，快照走 Redis） |
| 8084 | push | WebSocket 行情推送 |
| 8085 | sequencer | 定序内部接口，仅供 API 调用 |
| 8080 | ui | 旧版静态页面 |
| 5173 | Vite（前端仓库） | 前端开发服务器 |
| 3306 | MySQL | 系统服务 `mysql` |
| 6379 | Redis | token 与行情快照 |
| 9092 | Kafka | 事件总线 |

## 事件流与 Kafka 主题

| 主题 | 生产者 | 消费者 | 说明 |
| --- | --- | --- | --- |
| `sequenced-events` | sequencer | trading-engine（group `trading-engine`） | 定序事件，key 为 `sequenceId`，value 为 `SequencedEvent` JSON；引擎手动 ack，成功才提交偏移量 |
| `trade-events` | trading-engine | quotation（group `quotation-<随机 uuid>`） | 每笔成交一条 `TradeEvent(sequenceId, takerOrderId, makerOrderId, price, quantity, createdAt)`；quotation 每次重启用新消费组从头重放重建 K 线 |
| `processed-events` | trading-engine | quotation（固定 group `quotation-processed`） | 引擎每处理完一个事件（充值/下单/撤单）发 `ProcessedEvent(sequenceId, type)`，quotation 收到即刷新快照，保证挂单、撤单不成交时盘口也能刷新 |

**引擎消费逻辑**：

1. `sequenceId <= lastProcessedSequenceId`：重复事件，直接丢弃（防止充值重复入账）。
2. `previousId != lastProcessedSequenceId`：发现丢事件，返回 `GAP`，不处理、不 ack，等待补齐。
3. 正常事件：`DEPOSIT` 充值、`CREATE_ORDER` 下单并撮合清算、`CANCEL_ORDER` 撤单；有成交则逐笔发布 `trade-events`，随后发布 `processed-events`，最后 ack 并推进 `lastProcessedSequenceId`。

## 数据模型

MySQL `warp_exchange` 库两张表：

- `users(id, email, password_hash, created_at)`：自增从 2 开始（1 号留给负债账户），`email` 唯一索引；密码只存哈希。
- `sequenced_events(sequence_id PK, previous_id, created_at, type, user_id, order_id, direction, price, quantity, asset_type, amount)`：全系统账本源头，金额用 `DECIMAL(36,18)` 精确存储；引擎重启按 `sequence_id` 顺序重放全部事件恢复资产、订单簿与全量订单档案。

运行期派生状态都在内存/Redis，可由事件重放重建：

- 引擎内存：资产账本、活动订单双索引、全量订单档案（含已成交/已撤销，供历史查询）、买卖订单簿、已处理最大序号。
- Redis `market:snapshot`：行情全量快照；`market-updated` 频道：快照更新通知。
- Redis 登录 token（`UserService` 使用）。

## 交易规则

- **下单校验**：`direction` 必填，`price`、`quantity` 必须大于 0，非法请求在 API 层拒绝，不进定序器。
- **冻结**：买单冻结 `price × quantity` 的 USD，卖单冻结 `quantity` 的 BTC；余额不足下单失败（不产生订单）。
- **撮合**：价格优先、时间优先；成交按 Maker 价格结算，Taker 出价更高的差价退回。
- **订单状态**：`OPEN`、`PARTIALLY_FILLED`、`FULLY_FILLED`、`CANCELLED`。
- **撤单**：校验订单属于当前用户且仍活动；撤销时解冻剩余未成交部分对应的冻结资产。
- **金额精度**：全程 `BigDecimal`；接口返回金额/数量统一去掉尾零并转字符串（如 `60000`、`0.5`），避免 JSON 浮点误差。
- **对账**：`/internal/status` 的 `totalZero` 检查所有用户每种资产可用+冻结之和是否为零。

## API 接口

### 对外接口（API 进程，`http://localhost:8081`）

除 `/api/register`、`/api/login`、`/api/orderbook`、`/api/klines`、`/api/ticker` 外，其余接口需带请求头 `Authorization: Bearer <token>`，缺少或无效返回 `401 {"error":"unauthorized"}`；参数错误返回 `400 {"error":"..."}`。

| 方法 | 路径 | 鉴权 | 说明 |
| --- | --- | --- | --- |
| POST | `/api/register` | 否 | 注册，body `{"email","password"}`，返回 `{userId, email}` |
| POST | `/api/login` | 否 | 登录，body `{"email","password"}`，返回 `{token, userId, email}` |
| GET | `/api/assets` | 是 | 当前用户资产，返回 `[{type, available, frozen}]`（USD、BTC） |
| POST | `/api/deposit` | 是 | 充值，body `{"assetType":"USD\|BTC","amount"}`，异步受理，返回受理标记与事件序号 |
| POST | `/api/orders` | 是 | 下单，body `{"direction":"BUY\|SELL","price","quantity"}`，异步受理 |
| GET | `/api/orders` | 是 | 当前用户活动订单（未完全成交、未撤销） |
| GET | `/api/orders/history` | 是 | 当前用户全部订单（含已成交、已撤销），按创建时间倒序 |
| POST | `/api/orders/{orderId}/cancel` | 是 | 撤单，异步受理，返回 `cancelled` 表示订单是否属于当前用户且仍活动 |
| GET | `/api/orderbook` | 否 | 盘口 `{buyOrders, sellOrders}`，买盘降序、卖盘升序 |
| GET | `/api/klines?interval=MINUTE` | 否 | 从 Redis 快照取 K 线数组，`interval` 为 `SECOND/MINUTE/HOUR/DAY`，默认 `MINUTE`，最多 60 根 |
| GET | `/api/ticker` | 否 | 最新成交价 `{lastPrice}`，无快照时为空字符串 |

订单视图字段：`orderId, userId, direction, price, quantity, unfilledQuantity, status, createdAt`（毫秒时间戳）。

### 引擎内部接口（`http://localhost:8082/internal`，无鉴权，仅供 API 调用）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| GET | `/internal/status` | 引擎进度与对账：`{lastProcessedSequenceId, totalZero}` |
| GET | `/internal/assets/{userId}` | 用户资产 |
| GET | `/internal/orders/{userId}` | 用户活动订单 |
| GET | `/internal/orders/{userId}/history` | 用户全部订单（含历史），按创建时间倒序 |
| GET | `/internal/orderbook` | 盘口 `{buyOrders, sellOrders}` |

### 定序内部接口（`http://localhost:8085/internal/sequence`，无鉴权，仅供 API 调用）

| 方法 | 路径 | 说明 |
| --- | --- | --- |
| POST | `/internal/sequence/deposit` | 充值事件：发号 → 落库 → 发 Kafka |
| POST | `/internal/sequence/orders` | 下单事件：发号 → 落库 → 发 Kafka |
| POST | `/internal/sequence/cancel` | 撤单事件：发号 → 落库 → 发 Kafka |

## WebSocket 行情推送

- 地址：`ws://localhost:8084/ws/market`
- 允许的页面来源：`http://localhost:8080`、`http://localhost:5173`
- 连接建立后立即推送当前快照，之后每次快照刷新广播一帧完整 JSON（整帧替换，无增量）：

```json
{
  "type": "market",
  "lastPrice": "60000",
  "buyOrders": [
    {"orderId": 5, "userId": 4, "direction": "BUY", "price": "50000",
     "quantity": "0.5", "unfilledQuantity": "0.5", "status": "OPEN", "createdAt": 1798428706651}
  ],
  "sellOrders": [],
  "klines": {
    "SECOND": [{"startTime": 1798416000000, "open": "60000", "high": "61000", "low": "60000",
                "close": "61000", "volume": "3.5", "tradeCount": 5}],
    "MINUTE": [], "HOUR": [], "DAY": []
  },
  "ticks": [
    {"price": "60000", "quantity": "1", "createdAt": 1798508160553}
  ]
}
```

- `klines` 每个周期最多 60 根，按时间从旧到新；`ticks` 为最近成交，最多 50 笔，新的在前。
- 页面侧盘口按价位聚合展示前 10 档（前端 `OrderBook.vue` 处理），最近成交与历史订单由前端 `RecentTicks.vue`、`OrderTable.vue` 展示。

## 目录结构

```
WarpExchange/
├── common/                 公共模型与事件记录
├── sequencer/              定序进程（8085）：发号、事件落库、发 Kafka
├── trading-engine/         交易引擎（8082）：重放/消费事件、资产、订单、撮合、清算、内部查询
├── api/                    对外 API（8081）：鉴权、校验、转发定序/引擎、读行情快照
├── quotation/              行情进程（8083）：K 线聚合、最近成交、快照发布
├── push/                   推送进程（8084）：WebSocket 广播
├── ui/                     旧版静态页面（8080）
├── start-all.bat           一键启动脚本（不含 MySQL）
├── warp-simulator.py       模拟交易机器人脚本
└── README.md
```

## 测试

- `mvn clean test`：运行全部模块单元测试。覆盖资产冻结清算、订单双索引与全量档案、撮合与部分成交、撤单解冻、事件重放与去重/查漏、Kafka 发布与消费、K 线聚合与最近成交、快照组装、API 鉴权与参数校验、引擎客户端转发、CORS、WebSocket 来源限制等。
- 修改代码后需同步编写或更新测试，交付前保证全部测试通过（见 `AGENTS.md`）。
- 前端仓库的构建检查为 `npm run build`（`vue-tsc --noEmit && vite build`）。

## 协作约定

- 每次改动完成后创建一个对应的 Git commit。
- 每次改动后编写或更新相关测试，交付前确保全部测试和验证通过。
