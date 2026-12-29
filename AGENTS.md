# 项目工作规范

本文件为项目级约束，与全局 `AGENTS.md` 同时生效；冲突时以用户当次指令为准，其次本文件，其次全局默认规范。

## 开工前阅读

- 先读 `.agents/docs/android-tool-map.md`，按图复用既有工具，禁止重复造轮子。
- 涉及对应模块时阅读 `.agents/docs/` 内的现状文档：
  `media-metadata.md`（影视资料）、`library-view.md`（影视库）、`tablet-layout.md`（自适应布局）、
  `subtitle-style.md`（字幕）、`danmaku-mobile.md`（弹幕）、`syncplay.md`（一起看）、`settings-md3.md`（设置页）、
  `adaptive-xml-reference.md`（自适应布局参考）。
- 修改前搜索目标包周边实现，沿用既有命名、分层与依赖方向，不因个人偏好改动无关代码。

## 工具复用

- 网络请求：优先 `com.github.catvod.net.OkHttp`；需要限流、优先级或熔断时走模块已有调度器（如 `metadata.RequestScheduler`）。
- 异步与线程：优先 `Task` 与 `App.post`；只有常驻 worker 或看门狗才可自建线程池，并命名线程、设为守护线程。
- JSON：优先 `com.github.catvod.utils.Json` 与 `App.gson()`；不得在业务包里另写一套解析工具。
- 设置持久化：使用 `Prefers` 与 `setting/` 下的设置类，不直接操作 SharedPreferences。
- 文本处理、摘要加密、URL 解析、日期格式、图片加载、提示与事件分别复用
  `Trans`、`Crypto`、`UriUtil`、`Formatters`、`ImgUtil`、`Notify`、`RefreshEvent`。
- 版本号与 User-Agent 使用 `BuildConfig.VERSION_NAME`，不得硬编码版本号。
- 新增工具前先确认现有工具无法覆盖；确需新增时放在合适的现有工具包中，并同步更新工具类地图。

## 代码与异常

- 使用项目既有语言与写法（Java、XML、ViewBinding，Material 3 控件），不擅自引入新依赖或 Kotlin/Compose。
- 捕获具体异常；禁止静默 `catch (Throwable ignored)`。网络、解析、数据库与回调边界至少记录
  `Log.w(TAG, "场景", e)`；仅对可证明无害的可选字段取值使用窄范围 `catch (Exception ignored)`。
- 不吞掉回调异常，不在业务代码中打印敏感信息（API Key、Cookie、凭据）。
- 注释说明意图与约束，不复述代码字面含义；避免逐行注释噪声。
- 修改公共接口、缓存键或数据表时同步评估兼容与清理逻辑；Room 变更必须提供 Migration，不得清空既有表。

## 文档维护

- `.agents/docs/` 只保留现状说明与设计约束，采用「综述、目录、细节」结构，单篇不超过 200 行。
- 不写流水账：不记录日期、改动清单、验收清单、分期计划、历史对比或“本期新增”；直接描述当前行为与约束。
- 实现完成后同步更新对应现状文档；已过期或被取代的文档直接删除或合并，避免文档与代码不一致。
- 踩坑记录按全局规范写入 `.agents/memories/codes/` 并在代码处留两行指针。

## 验证与提交

- 改完必须实际执行编译验证，并清掉中间产物避免命中旧结果：
  `sh gradlew --no-build-cache :app:compileMobileDebugJavaWithJavac :app:compileLeanbackDebugJavaWithJavac`。
- 涉及布局、资源或数据绑定改动时确认生成的 Binding 与资源编译通过；`git diff --check` 通过。
- 提交前核对暂存范围，不提交构建产物、密钥与临时文件；提交信息遵循全局规范的
  conventional commits 与简体中文标题要求，描述不超过五行。
- 未经用户要求不执行 `git push`，不使用 `git commit --amend` 或 `--no-verify`。
