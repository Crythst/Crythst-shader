# Crythst Shader TODO

状态标记：`[ ]` 未开始，`[~]` 进行中，`[x]` 已完成。

## 明确目标 / 立场

- [x] **支持目标确认**：明确**不兼容 Sodium**（其当前优化表现不理想，且区块渲染管线与 RenderPearl / Vulkan 路径冲突；不依赖、不适配、不担保同装）。
- [ ] **明确支持 Crythst-boost**：与 `../Crythst-boost` 兼容是必须支持的目标，稍后处理（见下方专项）。

## Crythst-boost 兼容（稍后处理）

> Crythst-boost 是面向 Minecraft / Fabric 26.4.1 的性能模组（服务端 Rust 方块更新调度，客户端方块实体/展示实体/文字/粒子等提取与渲染优化，保留原版行为/渲染回退路径）。
> 本项目必须与其协同工作，而不是像 Sodium 一样排除。

- [ ] **依赖与加载顺序**
  - 在 `build.gradle` 加入对 Crythst-boost 的软依赖/编译期依赖（本地 sibling jar：`../Crythst-boost/build/libs/...`，可用 Gradle 属性覆盖），运行时不强制存在。
  - `fabric.mod.json` 增加 `recommends` / `suggests`（或可选依赖声明），避免硬依赖导致未安装 Boost 时无法启动。
  - 在客户端启动时检测 Boost 是否加载，日志与调试界面显示 Boost 协同状态。
- [ ] **渲染阶段协同**
  - 确认 Boost 的客户端提取/渲染优化（方块实体、展示实体、文字、粒子）与 `ShaderRenderBridge` 的帧通道顺序：Boost 优化提交必须发生在光影提取/后处理之前，不能被 `AFTER_PORTALS` 后处理链跳过或重复提交。
  - 与 Boost 的 `RuntimeTextureCache` / 动态纹理/实体渲染扩展点对齐，确保光影 pack 选项、纹理绑定、uniform 更新不会破坏 Boost 的缓存失效逻辑。
  - 核对 Boost 的客户端剔除（距离/视锥剔除）在光影 G-buffer/阴影/法线等额外 pass 下仍可见性一致，避免阴影或反射缺块。
- [ ] **资源与线程协调**
  - 异步编译线程池与 Boost 的 native/提取线程互不阻塞；共享缓存目录/配置写入时保持原子写。
  - 在资源重载、光影包切换、维度切换时与 Boost 的缓存/提取状态同步清理，避免陈旧纹理或缓存泄漏。
- [ ] **回退与测试**
  - Boost 存在但光影关闭时保持 Boost 原始行为；Boost 可回退到原版路径时，光影渲染也回退到原版/无光影路径。
  - 增加 Boost 协同的集成/冒烟测试与手动测试清单（单人进世界自动编译、切换光影、重载资源、多维度）。
  - 与 Boost 的版本变更保持编译期接口检查，变更时更新此清单。

## 渲染管线里程碑

- [x] 旧 GLSL → 通用 IR → Vulkan SPIR-V 编译链路与磁盘缓存。
- [x] 进入游戏默认异步编译、逐阶段实时进度、按包保存失败状态、HUD/界面进度显示。
- [x] Iris 风格光影包选择、Iris/OptiFine 选项解析（lang/settings/sliders/profiles/const 覆盖）与选项界面。
- [x] 真实光影包编译回归：iterationT 3.2.0、Sundial Alpha、iterationRP 0.7.3/0.7.11/0.7.14、photon v1.0a 全部阶段编译通过并通过 `spirv-val --target-env vulkan1.0`。
- [x] 旧 GLSL 特性补齐：多维数组、图像/原子/`textureGather`/`modf`、隐式属性与 uniform、`DRAWBUFFERS`/`RENDERTARGETS` 与 `program.*.enabled`、world 维度目录。
- [x] 全部程序阶段接入 Vulkan 管线：`shadow*` → `gbuffers_*` → `deferred*` → `composite*` → `final` 顺序执行（几何阶段采用全屏代理通道，延迟/后处理为真实多目标全屏 pass）。
- [x] `colortex0..15` 离屏渲染目标格式/clear 解析（`colortexNFormat/ClearColor/Clear`）与 `DRAWBUFFERS`/`RENDERTARGETS` 多目标输出链（含读写同目标快照、主画面预览填充）。
- [x] 离屏目标管理：`depthtex0` 主深度 + `depthtex1/2` 逐帧深度拷贝、`shadowtex*`/`shadowcolor0/1`、`gaux1..4` 独立目标与跨帧历史保持（`clear=false` 目标持久化）。
- [x] 光影声明纹理：`texture.*` 解析（路径/类型/格式/尺寸）、PNG 与 `minecraft:` 资源/方块图集加载、缓存、采样器过滤与按阶段/名称绑定。
- [x] 常见帧 uniform：相机视图/投影矩阵及逆/上帧矩阵、shadow 矩阵、相机位置/上帧位置、太阳/月亮/雾/天空颜色、天气/时间、`isEyeInWater`、雾范围、屏幕/像素尺寸、TAA 抖动（0）等。
- [x] 全部程序阶段执行链路完成（`shadow*`/`gbuffers_*`/`deferred*`/`composite*`/`final`，几何阶段采用全屏代理通道；逐区块/实体顶点缓冲的精确世界几何作为后续增强）。
- [x] 3D/数组纹理声明解析与安全降级（受 RenderPearl 当前多层纹理 API 限制，2D PNG/资源纹理完整加载）。
- [x] 真实光影包全量编译/SPIR-V 校验回归（iterationT、Sundial、iterationRP ×3、photon v1.0a）。

## 其他

- [ ] 发布 jar 打包与许可证/NOTICE 完善。
- [ ] 补充文档（架构、扩展点、已知不支持项）。

## 真正 Iris 级完整渲染（进行中）

- [x] 着色器阶段接口链接：按变量名重映射 fragment input location 到 vertex output（`SpirvLinker`），并按名称稳定分配跨阶段 UBO 偏移/sampler binding（`StableShaderLayout`），使 vertex+fragment 可组成同一 Vulkan pipeline。
- [x] 顶点着色器兼容改写：`gl_Vertex/gl_Color/gl_Normal/gl_MultiTexCoord*` 降级到 `vaPosition/vaColor/vaNormal/vaUV*` + `chunkOffset`。
- [x] 地形几何捕获：`SectionBufferBuilder` 编译时同步生成含颜色/UV/光照/法线/切线/方块 ID 的紧凑 CPU 几何；`CompiledSectionMesh` 持有并在销毁时释放；按当前 pack 顶点布局上传并保留 section 相对位置。
- [x] 特性几何捕获：`StagedVertexBuffer` 上传时按 pack 布局转换实体/方块实体/粒子等 `RenderType` 顶点，`PreparedRenderType` 记录绘制参数与纹理。
- [x] 真正 G-buffer/shadow pass：`GeometryRenderer` 以捕获的 vanilla 几何重放 `shadow*` 与 `gbuffers_*` 程序到 shadow depth/color 与 colortex 目标，带独立 G-buffer 深度、逐 draw chunkOffset/矩阵/纹理 uniform、真实渲染通道与渲染管线。
- [x] 后处理链基于真实 G-buffer：几何写入的 colortex 目标标记有效，deferred/composite/final 可消费；仅当几何未写 colortex0 时才用 vanilla 主画面填充。
- [ ] RenderPearl 内部能力补齐：compute pipeline/dispatch、storage buffer/image、3D 纹理、完整 descriptor 类型。
- [ ] 计算着色器支持：`ExecutionModel GLCompute`、`LocalSize`、shared memory/barrier、subgroup/atomic、SSBO 写入（shadowcomp/composite *.csh 仍未执行）。
- [ ] 方块 `mc_Entity` 按 `block.properties` 映射真实材质 ID（当前使用 10000+blockStateId 默认值）；entityId/blockEntityId/currentRenderedItemId 精确逐对象 uniform。
- [ ] 天空/手部/云/天气/线框/调试几何接管；完整阴影矩阵/阴影距离/级联与法线变换细节校验；多世界维度/历史帧/TAA 完整 uniform。
- [ ] 运行时在实际 Minecraft 客户端内联调验证（当前仅离线编译/单测/spirv-val 验证）。
