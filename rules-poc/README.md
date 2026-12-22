# 计价与提成规则引擎原型（rules-poc）

验证架构方案第 6.4、8、9 节的设想：**一份规则（决策表 + CEL 表达式）在云端 Java 和门店网关 Go 上算出完全相同的结果**，网关离线时也能计价。

## 目录（2026-12 起）

- **正式 Java 实现**：`backend/moozu-framework-rules`（权威实现，云端用）。原 `rules-poc/java` 原型已废弃并删除源码，见 `java/README.md`。
- **正式 Go 实现**：`gateway/internal/rules`（门店网关断网计价用，2026-12-22 由 `rules-poc/go` 移入，原目录已删除），算法与 Java 逐步对应。
- **共享用例与规则（唯一权威副本）**：`backend/moozu-framework-rules/src/test/resources/rules-poc/`
  - `rules/rules.json`：正式规则：中国店房费 v1/v2、`cn-ktv-room-last`（低消策略 LAST）、美西店房费、技师提成 v1/v2
  - `rules/rules-malicious.json`：安全测试用的恶意/错误规则
  - `cases/cases.json`：共享用例（49 条），Java、Go 读同一份
  - 原 `rules-poc/rules`、`rules-poc/cases` 两份副本已删除，避免两份不一致。

## 怎么运行

```bash
cd backend && mvn -B -o -pl moozu-framework-rules -am test   # 49 条共享用例 + 沙箱 / 低消策略单测
cd gateway && go test ./internal/rules/...                   # 默认读上面的后端用例目录
```

- 用例目录可以覆盖：Java 用 `-Drules.poc.root=...`，Go 用 `RULES_POC_ROOT=...`。
- 任何算法改动必须两边同步，并在共享用例里加用例；两边对同一份 `expected` 做整对象严格相等比较。

## 规则格式

`rules.json` 的结构是 `{ "schemaVersion": 1, "ruleSets": [ ... ] }`，每个 ruleSet 是**一个规则的一个版本**，自身完整，不引用其他版本。

### 房费规则（kind = ROOM_PRICING）

```jsonc
{
  "ruleId": "cn-ktv-room",
  "version": 2,
  "effectiveFrom": "2026-07-01T00:00:00+08:00",   // 带偏移的 RFC3339，解析成 UTC 瞬时
  "kind": "ROOM_PRICING",
  "currency": "CNY",                               // 金额都是该币种的最小单位（分）
  "businessDayCutover": "06:00",                   // 营业日切换时间（门店本地墙钟）
  "timeBands": [                                   // 时段：从 start 开始，到下一个时段开始为止
    {"code": "DAY",   "start": "06:00"},           // 第一个时段必须从切换时间开始
    {"code": "NIGHT", "start": "18:00"},
    {"code": "LATE",  "start": "02:00"}            // 早于切换时间的，属于同一营业日的次日凌晨
  ],
  "calendar": {
    "weekendDays": ["SAT", "SUN"],
    "holidays": ["2026-05-01", ...],               // 按"营业日"判断，不按自然日
    "makeupWorkdays": ["2026-05-09", ...]          // 调休上班，按工作日计价
  },
  "priceTable": [                                  // 决策表：房型 × 日期类型 × 时段 → 每小时单价、低消
    {"roomType": "SMALL", "dayType": "HOLIDAY", "band": "*",     "pricePerHour": 12000, "minCharge": 30000},
    {"roomType": "SMALL", "dayType": "WEEKEND", "band": "NIGHT", "pricePerHour": 9000,  "minCharge": 25000},
    {"roomType": "SMALL", "dayType": "*",       "band": "NIGHT", "pricePerHour": 8500,  "minCharge": 20000},
    ...
  ],
  "minChargePolicy": "MAX",                        // 可选，转房低消策略：MAX（默认，各段最大）/ LAST（最后一段房型）
  "expressions": {                                 // 可选的 CEL 表达式，返回值必须是 int
    "freeMinutes": "totalMinutes >= 240 ? 60 : (totalMinutes >= 180 ? 30 : 0)",
    "discountBps": "isMember ? (memberLevel == 'GOLD' ? 8500 : 9000) : 10000"
  }
}
```

- **决策表**：`"*"` 是通配符。按行顺序取第一条命中的（first-hit），所以具体的行要放在通配行前面。没有命中时报 `NO_MATCHING_ROW`。
- **日期类型**：按营业日判断，优先级是节假日 > 调休上班日 > 周末 > 工作日。例如周五晚上唱到周六凌晨，整段都属于周五营业日，按工作日计价（用例 R05）。
- **表达式变量**（房费）：`totalMinutes`、`isMember`、`memberLevel`、`goodsAmount`、`roomFee`，全部是标量。
  - `freeMinutes`：赠送分钟数，默认 0。结果会截到不超过总时长，负数报 `INVALID_RESULT`。
  - `discountBps`：折扣，单位是万分比，默认 10000（不打折），必须在 0 到 10000 之间。表达式**只返回比例**，乘法和舍入由引擎统一做。

### 提成规则（kind = COMMISSION）

```jsonc
{
  "ruleId": "tech-commission", "version": 1, "effectiveFrom": "...", "kind": "COMMISSION", "currency": "CNY",
  "levelTable": [{"level": "JUNIOR", "coefficientBps": 2000}, {"level": "SENIOR", "coefficientBps": 3000}, {"level": "MASTER", "coefficientBps": 4000}],
  "expressions": {"commission": "itemPrice * coefficientBps / 10000 + (requested ? 1500 : 0)"}
}
```

表达式变量：`itemPrice`、`coefficientBps`、`requested`（是否点钟）、`technicianLevel`、`itemCode`。

### 版本选择

- 默认用**开台时间**（第一段的开始时间）或服务开始时间，取 `effectiveFrom <= 该时间` 中最晚生效的版本。**整单只用一个版本**，所以跨过新版本生效时间的旧单仍然按旧版本算（R17）。
- 输入里带 `ruleVersion` 时精确使用该版本，用于复算和争议处理（R19、C06）。

## 计价算法（两边逐步对应）

1. **校验输入**：时区必须是合法的 IANA 名称；各段按顺序排列且不重叠；结束时间不早于开始时间。
2. **选版本**，再**校验币种**。
3. **分段**：每段的开始、结束都先截断到整分钟。从开始时间往后走，先算当前时刻属于哪个营业日。营业日 bd 的定义是 `dayStart(bd) <= t < dayStart(bd+1)`，`dayStart` 就是本地切换时间对应的瞬时。再求出该营业日内各时段的边界瞬时，在最近的边界处切开，查决策表。**转房**就是多个段，各段按自己的房型查表。
4. **算赠送分钟**：执行 `freeMinutes` 表达式，从时间轴尾部（最后一段）往前扣减 `chargedMinutes`。
5. **算每段金额**：`amount = round_half_up(pricePerHour × chargedMinutes / 60)`，用大数做中间运算。
6. `subtotal = 房费 + 商品`，`折后 = round_half_up(subtotal × bps / 10000)`。
7. **低消**：按规则的 `minChargePolicy` 取低消：`MAX`（默认）取所有时长大于 0 的明细命中行的低消**最大值**；`LAST` 只看最后一个有时长的转房段（该段内跨时段时取其中最大值）。**低消不打折**：拿折后金额和低消比较，不足的补足，作为 `minChargeTopUp`。
8. 输出完整的计价过程：每段的营业日、日期类型、时段、起止时间（UTC）、分钟数、单价、金额，便于存档和复算。

所有金额都是 int64 加币种，不用浮点。超出 int64 时报 `OVERFLOW`，不会回绕。

## 共享用例（cases/cases.json）

每条用例包含 `id`、`kind`（ROOM / COMMISSION）、`rulesFile`、`input`、`expected`。`expected` 是完整结果，或者 `{"error": "CODE"}`。**两边都做整对象严格相等比较**，任何字段不一致都会失败。

| 覆盖点 | 用例 |
|---|---|
| 单时段 / 跨时段（白天→晚场） | R01, R02 |
| 跨零点（晚场→深夜） / 跨营业日切换点 / 通宵三段 | R03, R04, R07 |
| 周五通宵仍算工作日 / 周末晚场 | R05, R06 |
| 节假日 / 节前夜跨入节日 / 调休周六 | R08, R09, R10 |
| 低消补足（含商品、含赠送后不足） | R02, R05, R06, R10, R13 |
| 会员折扣与低消（折后不足补低消 / 折后仍高于低消） | R11, R12 |
| 转房分段（小→大、大→小且跨时段） | R13, R14 |
| 0 时长 / 秒级截断 | R15, R16 |
| 低消策略 LAST（转房按最后一段 / 最后一段无时长 / 最后一段跨时段）、MAX 对照 | R32–R35 |
| 版本切换：旧单用旧版本 / 新单用新版本 / 指定版本复算 | R17, R18, R19, C05, C06 |
| 舍入：非整除单价、恰好 .5 用 HALF_UP | R20, R21 |
| 极端大金额（9e18，中间乘积超出 int64）/ 溢出报错 | R22, R23, R24, C08 |
| 夏令时空档 / 夏令时回拨（美西） | R28, R29 |
| 错误：币种、时间倒序、无匹配行、无可用版本、段重叠 | R25, R26, R27, R30, R31 |
| 提成三种等级、点钟奖励、CEL 整数除法截断、未知等级 | C01–C04, C07 |
| 安全：非白名单函数 / 推导式嵌套 / 未声明变量 / 除零 / 负结果 / 超长 | S01–S06 |

期望值是手工算的（不是拿引擎输出回填）。两边实现第一次运行就全部通过，作为交叉验证。

## 安全（CEL 沙箱）

两边的措施一一对应：

| 措施 | Java（cel-java） | Go（cel-go） |
|---|---|---|
| 函数白名单 | 解析后遍历 AST，函数名必须在白名单（算术、比较、逻辑、三元、`in`、索引、`size`）里，否则报 `FORBIDDEN_FUNCTION`。这一层两边代码相同 | 同左 |
| 纵深防御 | `setStandardEnvironmentEnabled(false)` + `CelStandardDeclarations` / `CelStandardFunctions` 只包含白名单函数 | `NewCustomEnv` + `StdLibSubset`，只包含白名单函数和 all/exists/map/filter 宏 |
| 静态复杂度 | 长度不超过 1000（UTF-16 码元）；推导式不能嵌套（包括作为另一推导式的迭代源）；否则报 `TOO_COMPLEX` | 同左（长度同样按 UTF-16 码元计） |
| 运行期上限（兜底） | cel-java **没有 cost limit**，对应机制是 `CelOptions.comprehensionMaxIterations(1000)`，是整次求值的全局迭代预算，超出报 `ITERATION_BUDGET_EXCEEDED` → `COST_LIMIT` | `cel.CostLimit(100000)` + `InterruptCheckFrequency`，超出 → `COST_LIMIT` |
| 整数溢出 | `errorOnIntWrap(true)`，报 `NUMERIC_OVERFLOW` → `OVERFLOW` | 默认就报错（`integer overflow`） → `OVERFLOW` |
| 确定性 | CEL 没有 `now()`、IO 和随机数；所有输入由引擎显式传入 | 同左 |

## 一致性结论

- **共享用例（原型阶段 45 条，现 49 条）Java 和 Go 的输出逐字段完全相同**。覆盖金额、分段明细、营业日、日期类型、版本号和错误码，包括夏令时、9e18 级金额、HALF_UP 边界、CEL 截断除法和 CEL 溢出。
- 能做到一致有一个前提：**下面这些坑都要显式处理**。直接用两边的默认行为，至少会在夏令时、成本上限、空时区、JSON 数字比较这几处出现不一致。
- 运行期成本上限的**语义两边本来就不同**。所以设计成"静态规则保证两边都触达不了运行期上限"：静态规则下迭代总数不超过列表字面量元素数（约 500），运行期上限只作兜底。各自的单测（绕过静态规则）证明兜底确实生效。

## 发现的坑

1. **Go `time.Date` 在夏令时空档里的结果和 Java 相反**（实测）。`America/Los_Angeles` 2026-03-08 02:30 这个墙钟时间不存在：Go 给出 01:30 PST（往回拨，09:30Z），Java `ZonedDateTime.of` 给出 03:30 PDT（往后顺延，10:30Z）。Go 文档本来也写着空档里"不保证选哪个"。Go 侧因此自己实现了 `resolveLocal`，按 Java 的语义处理：空档往后顺延，重叠取较早的偏移。用例 R28 专门覆盖。
2. **`time.LoadLocation("")` 返回 UTC，`"Local"` 返回本机时区，都不报错**；Java 的 `ZoneId.of("")` 会抛异常。门店时区配置缺失时，网关会静默按 UTC 计价。Go 侧必须显式拒绝这两个值。
3. **时区库版本**：Java 用 JDK 自带的 tzdb，跟着 JDK 升级；Go 默认读系统的 `/usr/share/zoneinfo`。两边版本不同，就可能在某国调整夏令时后算出不同的结果。网关已经 `import _ "time/tzdata"`，把时区库内嵌进二进制、版本固定。
4. **整数除法与舍入**：
   - CEL 的 `int / int` 两边都是向零截断（C04：2999.7 → 2999）。Python 的 `//` 是向下取整，JS 走浮点。以后用其他语言写校验或报表时，结果会对不上，负数时尤其明显。
   - 引擎金额统一用 HALF_UP。Java `BigDecimal` 常见的 `HALF_EVEN` 会让 R21 变成 1624 而不是 1625；Go 里**绝不能**用 `math.Round(float)`。
   - Go `big.Int` 的 `Div` 是欧几里得除法，`Quo` 才是截断除法，和 Java `BigInteger.divide` 对齐。被除数非负时两者相同，但容易用错。
5. **中间乘积溢出**：`单价 × 分钟`、`金额 × 万分比` 在大金额时会超出 int64，即使最终结果不超（R23：9e18 × 9000）。两边都用大数做中间值，最终超出 int64 才报 `OVERFLOW`。
6. **cel-java 没有 cost limit**，只有全局迭代预算；cel-go 按代价单位计。实测：两层嵌套 31×31（992 次迭代）在 Java 迭代预算 1000 下能通过，而 Go 在 CostLimit=10000 时从 30×30 起就超限了，**同一条规则一边出价、一边报错**。所以加了两边完全相同的静态规则（禁止嵌套、长度上限），运行期上限放宽，只作兜底。
7. **错误分类**：cel-java 有 `CelErrorCode` 枚举，cel-go 只有错误文本（"integer overflow"、"cost limit exceeded"），只能按字符串匹配。升级 cel-go 后必须跑共享用例回归。
8. **默认标准库**：`cel.NewEnv` 会带上全部标准库（`matches` 正则、`timestamp`、字符串函数等），要用 `NewCustomEnv` + `StdLibSubset`；cel-java 要先关掉标准环境，再分别设置声明和运行时函数。两边的白名单 API 形态不同，所以额外加了一层自己的 AST 函数名白名单，保证错误码一致。
9. **JSON**：
   - Jackson 读出的小整数是 `IntNode`，和引擎输出的 `LongNode` 用 `equals` 比较不相等，要开 `USE_LONG_FOR_INTS`。
   - Go 的 nil 切片序列化成 `null` 而不是 `[]`（R15 的空明细）。
   - Go 解码到 `any` 时默认用 float64，9e18 会丢精度，要用 `UseNumber`。
   - 前端 JS 同样丢精度：**金额在 API 上应该用字符串传**（和 ID 的约定一样）。
10. **长度计量**：Java `String.length()` 数的是 UTF-16 码元，Go `len()` 数的是 UTF-8 字节。表达式里有中文字面量时，长度上限两边判定不同。Go 侧改成按 UTF-16 码元计。
11. **JDK 版本**：本机 `mvn` 的 `JAVA_HOME` 指向 JDK 21，`release 25` 会直接编译失败（"release version 25 not supported"）。CI 要显式设置 `JAVA_HOME`，或者用 Maven toolchains。

## 原型中做出的业务约定（正式实现前需产品确认）

- 时间截断到分钟：开始和结束都向下取整，秒数不计费。
- 赠送时长从时间轴尾部扣减，也就是扣最后一段、通常最贵的晚场或深夜场（已确认保持，不做配置）。
- 转房的低消默认取各段命中行的最大值，品牌可在规则版本里设 `minChargePolicy: LAST` 改为按最后一段房型（已确认）。
- 0 时长的段不触发低消；误开台不再依赖"0 时长不收低消"，改由会话取消接口 `POST /admin-api/trade/session/cancel` 处理（已确认）。
- 会员折扣作用于"房费 + 商品"，低消和折后金额比较，补足部分不打折。
- 整单一个规则版本，按开台时间选。

## 对正式实现的建议

1. **把共享用例当契约测试**：`cases.json` 放进一个独立的版本化制品（Git 子模块或 Maven/Go 都能拉取的制品），云端和网关的 CI 都要跑。每个租户的"黄金用例"也用同样格式。
2. **加差分模糊测试**：随机生成"时段、房型、商品、会员"的组合，Java 和 Go 的输出逐字段比对。原型只做了手写用例，夏令时和大金额这类边界更适合用随机生成来覆盖。
3. **规则发布流水线**：在云端编译、做静态校验（白名单、嵌套、长度、决策表覆盖完整性，即每个"房型 × 日期类型 × 时段"至少命中一行），再用 Java 和 Go（Go 校验器做成 CLI 或 sidecar）同时跑黄金用例和历史账单试算，**两边结果必须一致才允许发布**。规则包签名后下发网关，网关只接受签过名的包。
4. **表达式只返回比例或分钟数，不直接算金额**。提成目前让 CEL 直接做 `× / 10000`，结果是截断。建议改成表达式返回 bps，乘法和舍入由引擎统一做；舍入方式（HALF_UP、抹零到角或元）作为规则集参数。
5. **默认禁用宏**：计价表达式只需要标量变量，可以默认关闭 all/exists/map/filter，运行期上限就完全不会触达。如果确实需要，保持"不嵌套 + 长度上限"的静态规则。
6. **固定并记录时区库版本**：网关内嵌 tzdata，云端 JDK 的 tzdb 升级节奏要和网关对齐；账单上记录 tzdb 版本，复算时可以追溯。
7. **账单存档**：存 `ruleId + version + 完整明细（本原型的输出）`，满足架构方案 6.2 节"存规则版本和计价过程"的要求。网关离线账单的计价时间来自命令日志（单调时钟加序号），不用系统时间。
8. **金额 API 用字符串**，前端不做金额运算；币种跟着金额一起走，不同币种不能相加。
9. **还没覆盖的部分**：税和服务费行、套餐、多种优惠叠加的顺序、按次或按场计价、计费粒度（如不足 15 分钟按 15 分钟计）。这些都应该作为决策表或规则参数扩展，并补充共享用例。
