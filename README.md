# Crythst Shader

**Crythst Shader** 是依赖 [Crythst](../Crythst) 核心库的 Fabric 客户端模组（Minecraft 26.4.1 / Java 25），目标是在 26.4.1 的 RenderPearl / Vulkan 渲染器上兼容旧版 **Iris** 与 **OptiFine** 光影包。

- 模组 ID：`crythst_shader`
- Java 包名：`io.mikaple.crythst.shader`
- 依赖：Crythst 核心库（默认读取 `../Crythst/build/libs/crythst-26.4.1-0.1.0.jar`，可用 `-Pcrythst_jar=` 覆盖）

> **不兼容 Sodium 声明**
>
> 本项目**明确不兼容 Sodium，也不提供 Sodium 适配**。原因：Sodium 目前的优化表现并不理想，且其区块渲染替换管线与本项目基于 Minecraft 26.4.1 RenderPearl / Vulkan 的渲染路径相冲突。
>
> - Crythst Shader 不依赖 Sodium，所有光影编译与 Vulkan 后处理都走原版 RenderPearl + Crythst 渲染 API。
> - 本项目复用的是 Iris 的界面与光影包兼容逻辑，不是 Iris 的运行时，也不需要 Sodium。
> - 同时安装 Sodium 时产生的渲染冲突、崩溃或性能问题不在支持范围内，请在使用光影时移除 Sodium。
>
> **Crythst Boost 兼容性**：与 [Crythst-boost](../Crythst-boost) 的兼容是明确支持目标（不是可选项），需要与 Boost 的客户端提取/渲染优化协同工作；具体适配任务已列入 [`TODO.md`](TODO.md)，稍后处理。

## 核心设计

### 1. 统一编译管线：旧 GLSL → 通用 IR → Vulkan SPIR-V

```
shaderpacks/<pack>/shaders/*.{vsh,fsh}
        │
        ▼  Preprocessor（#include / #moj_import / 宏 / 条件编译 / 光影选项 #define）
预处理后的 GLSL
        │
        ▼  GlslLexer + GlslParser + SemanticAnalyzer
通用着色器 IR（io.mikaple.crythst.shader.ir）
  · 后端无关的类型、变量、结构体、表达式、控制流
  · 兼容 attribute/varying、gl_FragColor/gl_FragData、texture2D/textureCube、
    gl_ModelViewProjectionMatrix 等旧内置
  · 松散 uniform 自动打包为 std140 UBO（CrythstUniforms）
        │
        ▼  SpirvCompiler（io.mikaple.crythst.shader.spirv）
Vulkan SPIR-V（SPIR-V 1.0，GLSL.std.450，DescriptorSet 0）
        │
        ▼  ShaderDiskCache
缓存到 config/crythst_shader/cache/{spv,ir,meta}/…
```

- 编译中间产物 IR 与最终 SPIR-V 都按内容哈希缓存；哈希包含编译器版本、目标后端、光影包格式、程序名、阶段、全部宏定义（含光影选项）与预处理后的源码。修改选项或升级编译器会自动失效对应缓存。
- 支持目录与 `.zip` 光影包；识别 `shaders.properties` / `iris.properties` 判定 Iris / OptiFine 风格。
- 解析 `shaders.properties` 中的 `screen.*`、`slider.*`、`option.*.values/comment/default`、`profile.*`。

### 2. 进入游戏自动异步编译并缓存

- `ClientPlayConnectionEvents.JOIN` 与首个拥有 `level/player` 的 tick 会触发所选光影包的异步编译（默认开启，配置 `autoCompileOnJoin`）。
- `AsyncShaderCompiler` 使用守护线程池在后台按程序/阶段编译，单个程序失败不会中断其它程序；失败信息记录在状态中并显示在 UI。
- 编译结果写入磁盘缓存：下次进入游戏直接命中 SPIR-V/元数据缓存，只做加载不做重复编译。
- `CompileProgressHud` 在游戏内左上角显示异步编译进度条，失败时短暂提示。

### 3. Iris 风格界面

- **Video Settings → Shader Packs...**（Mixin 注入）或按与 Iris 一致的默认快捷键打开界面/操作光影：
  - `O`：光影包选择界面
  - `R`：重新加载光影
  - `K`：启用/禁用光影
  - 未绑定：线框模式（仅单人）
- `ShaderPackScreen`：光影包列表（含 Off），显示 Iris/OptiFine 标签；**光影名称后直接显示编译状态**：
  - 编译中：名称后显示进度条（与百分比）；
  - 失败：名称后标红 `Failed`；
  - 成功或未编译：不显示额外标记。
  - 底部按钮：Done / Cancel / Shader Pack Settings... / Open Shader Pack Folder / Refresh；底部显示光影描述与编译状态行。
- `ShaderPackSettingsScreen`：根据光影源码与 `shaders.properties` 自动生成布尔/枚举/滑块选项与 **Profile 预设切换**，切换预设会同步覆盖对应选项；保存到配置并触发按新选项重新编译。


### 4. 旧版光影兼容性验证

已对本机真实光影包做全量编译与 `spirv-val --target-env vulkan1.0` 校验（测试入口 `RealPackProbeTest`，通过 `CRYTHST_PROBE_PACKS=<shaderpacks目录>` 启用）：

| 光影包 | 格式 | 全部阶段编译 | SPIR-V 校验 |
| --- | --- | --- | --- |
| iterationT 3.2.0 | OptiFine | 84/84 | 全部通过 |
| Sundial Alpha Build 2025-08-29 | OptiFine | 110/110 | 全部通过 |
| iterationRP Alpha 0.7.3 / 0.7.11 / 0.7.14 | Iris | 92/92、94/94、94/94 | 全部通过 |
| photon v1.0a | Iris | 90/90 | 全部通过 |

兼容层覆盖的旧特性包括：

- `#include` / `#moj_import`、多行函数宏、`#if` 浮点常量表达式、`#error`；
- 旧内置（`gl_Vertex`、`gl_Normal`、`gl_MultiTexCoord*`、`gl_ModelViewProjectionMatrix`、`gl_FragData`、`gl_FragColor`、`texture2D`/`textureCube`/`shadow2D`、`ftransform`、`saturate`）；
- 旧属性/隐式 uniform（`vaPosition`、`vaUV*`、`taaJitter`、`dhMaterialId`、`dhProjection*`、`shadowtex*` 等）与 Distant Horizons 常量；
- 着色器源中的 `const`/`#define` 选项声明、`shaders/lang/*.lang` 标签与注释、`sliders`、`screen.*` 列布局、`profile.*` 预设；
- `DRAWBUFFERS` / `RENDERTARGETS` 输出目标注释、`program.<name>.enabled` 条件禁用、`world0/`、`world-1/`、`world1/` 维度目录；
- 数组构造（含多维数组）、矩阵/向量截断构造、函数重载、`switch` 贯穿、`textureGather`、`modf`、存储图像 `imageLoad`/`imageStore`/`imageAtomic*`、`layout(r32ui)` 等图像格式。

### 5. Vulkan 渲染接入

- `ShaderRenderBridge` 通过 Crythst 的公共渲染 API（`CrythstRenderEvents.registerFramePass` / `registerRenderStage`）在 `AFTER_PORTALS` 注册后处理帧通道；由于 Crythst 当前未在渲染流程中调用 `fireFramePasses`，由 `LevelRendererMixin` 在原版关卡 framegraph 执行前派发 `AFTER_PORTALS`，确保启用光影后处理 pass 真正每帧执行。
- `ShaderRenderRuntime` 使用 RenderPearl `CompiledRenderPipeline.CreateInfo` 直接以自产 SPIR-V 创建 Vulkan/OpenGL 后端管线；当前对 `composite*` 与 `final` 全屏后处理链执行：
  - 解析源码/属性中的 `colortexNFormat`、`colortexNClearColor`、`colortexNClear` 声明，维护 `colortex0..15` 离屏渲染目标（支持 RGBA8/16/16F/32F/UI/I、RGB10A2、R11F_G11F_B10F 等格式）；
  - 按 `DRAWBUFFERS` / `RENDERTARGETS` 进行多目标输出（最多 4 个颜色附件），支持同 pass 读写同一目标时的自动快照；
  - 帧开始时用原版主画面填充 `colortex0` 作为预览输入，并执行声明的 clear；`final` 输出到主画面，没有 `final` 时由最后一个写 `colortex0` 的 composite 呈现；
  - 上传 `CrythstUniforms` 与显式 uniform block 的标准 140 数据（含矩阵单位阵、常见帧 uniform）。
- 全部程序种类按 Iris 管线顺序执行：`shadow*` → `gbuffers_*` → `deferred*` → `composite*` → `final`。其中 `gbuffers_*`/`shadow*` 当前通过全屏代理通道配合主画面/深度与声明目标执行（不绑定真实区块/实体顶点缓冲），`deferred*`/`composite*`/`final` 在 `colortex0..15` 多目标链上执行。
- 深度/阴影/辅助目标：`depthtex0` 绑定主深度、`depthtex1/2` 为逐帧深度拷贝；`shadowtex*`/`shadowcolor0/1`、`gaux1..4` 为独立管理目标；`texture.*` 声明会从光影包内 PNG（以及 `minecraft:` 资源/方块图集）加载并绑定到对应采样器。
- 帧 uniform 补充了相机视图/投影矩阵及逆矩阵/上帧历史矩阵、相机位置与上帧位置、太阳/月亮/雾/天空颜色、天气、时间、`isEyeInWater`、夜视/失明、深度/雾范围、屏幕/像素尺寸等。
- 包纹理支持 PNG 软件 mipmap 链生成与 mipmap 采样；声明为 nearest 的纹理自动使用最近邻过滤。

## 配置

`config/crythst_shader/config.json`（由 Crythst `ConfigFile` 管理）：

```json
{
  "selectedPack": "ComplementaryReimagined_r5.5.1",
  "enabled": true,
  "autoCompileOnJoin": true,
  "compileOnStartup": true,
  "maxCompileThreads": 0,
  "cacheDirectory": "cache",
  "applyInGame": true,
  "packOptions": {
    "ComplementaryReimagined_r5.5.1": {
      "SHADOWS": "true"
    }
  }
}
```

## 构建与运行

要求 JDK 25+，并先构建 Crythst 核心库：

```bash
cd ../Crythst && ./glasew jar
cd ../Crythst-shader && ./glasew build
./glasew runClient
```

## 已知边界

- **不兼容 Sodium**：不实现 Sodium 的区块渲染管线集成，也不对与 Sodium 同装负责；原因见上方的“不兼容 Sodium 声明”。
- GLSL 前端覆盖常见旧版光影语法（宏、include、结构、函数、循环、分支、纹理采样、旧内置与兼容别名），但极端的 GLSL 4.x 特性、几何/计算着色器会报告为编译失败而不是静默忽略。
- 目前所有程序阶段均可编译、缓存并执行；`gbuffers_*`/`shadow*` 的几何输入采用全屏代理通道（使用原版主画面/深度与代理 UV，而非逐区块/实体顶点缓冲），因此世界几何的逐像素 G-buffer/阴影精度仍受该代理通道限制。
- 3D/数组纹理声明（`TEXTURE_3D` 等）在 RenderPearl 当前 API 不支持多层纹理，会安全降级为兜底纹理。
