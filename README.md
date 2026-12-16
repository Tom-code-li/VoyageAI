# VoyageAI

VoyageAI 是一个前后端分离的智能旅行规划系统。用户可以用自然语言生成旅行草稿，在地图上查看单日路线，并把确认后的行程保存到个人列表中。

## 功能特性

- 对话式 AI Agent 行程规划：支持 Function Calling 工具编排（本地图鉴检索、高德 POI 核实、景点测距防折返、天气预报）与 SSE 流式进度推送
- 景点知识库并发沉淀、热门景点轮播和城市分布统计
- 草稿与已保存行程状态隔离、详情查看和删除
- 高德地图 JS API 2.0（含安全密钥 `securityJsCode` / `serviceHost` 适配）前端打点展示
- 高德 Web Service 后端 POI 补全、路线规划与多级 Caffeine 缓存
- 大模型接口兼容 DeepSeek/OpenAI 风格的 `/chat/completions`，内置单用户限流与可观测降级

## 技术栈

- 前端：Vue 3、Vite、Pinia、Vue Router、Element Plus、Axios、ECharts、高德地图 JSAPI 2.0
- 后端：Spring Boot 3、MyBatis-Plus、Caffeine、MySQL、Lombok、Maven
- 数据库：MySQL 8+

## 目录结构

```text
VoyageAI/
├── backend/              # Spring Boot 后端
├── frontend/             # Vue 3 + Vite 前端
├── mysql/init/           # 数据库建表与演示数据
├── docker-compose.yml    # 一键编排 MySQL + 后端 + 前端
├── .env.example          # 环境变量示例
└── README.md
```

## 环境变量

项目不会在仓库中保存真实数据库密码或 API Key。请复制 `.env.example` 或 `frontend/.env.example` 后在本地填写真实值。

后端常用变量：

```env
DB_HOST=localhost
DB_PORT=3306
DB_NAME=travel_assistant
DB_USERNAME=root
DB_PASSWORD=your-db-password
AI_ENABLED=false
AI_BASE_URL=https://api.deepseek.com
AI_API_KEY=your-ai-api-key
AI_MODEL=deepseek-chat
AI_ENABLE_TOOLS=true
AI_ENABLE_JSON_MODE=true
AI_RATE_LIMIT_ENABLED=true
AMAP_WEB_SERVICE_KEY=your-amap-web-service-key
```

前端常用变量：

```env
VITE_API_BASE_URL=/api
VITE_AMAP_JS_KEY=your-amap-js-key
VITE_AMAP_SECURITY_JS_CODE=your-amap-security-js-code
# 生产环境也可通过代理地址替代明文安全密钥：
# VITE_AMAP_SERVICE_HOST=https://your-domain.com/_AMapService
```

> 说明：高德开放平台 2021 年 12 月 2 日之后申请的 JS API 2.0 Key **必须同时配置安全密钥**（`VITE_AMAP_SECURITY_JS_CODE` 或代理 `VITE_AMAP_SERVICE_HOST`）；后端使用的 `AMAP_WEB_SERVICE_KEY` 需在高德控制台单独申请 **Web 服务** 类型 Key。

## 本地运行

1. 初始化数据库（已有旧库升级请额外执行 `mysql/upgrade_add_itinerary_status.sql`）

```bash
mysql -u root -p < mysql/init/01_schema.sql
mysql -u root -p travel_assistant < mysql/init/02_seed.sql
```

2. 启动后端

PowerShell 示例：

```powershell
cd backend
$env:DB_HOST="localhost"
$env:DB_PORT="3306"
$env:DB_NAME="travel_assistant"
$env:DB_USERNAME="root"
$env:DB_PASSWORD="your-db-password"
$env:AI_ENABLED="true"
$env:AI_API_KEY="your-ai-api-key"
$env:AMAP_WEB_SERVICE_KEY="your-amap-web-service-key"
mvn spring-boot:run
```

后端默认监听 `http://localhost:8080`。

3. 启动前端

```bash
cd frontend
cp .env.example .env
npm install
npm run dev
```

前端默认监听 `http://localhost:5173`，开发代理会把 `/api` 转发到后端 `8080` 端口。

## Docker Compose 一键部署

在项目根目录复制 `.env.example` 为 `.env` 并填入真实配置后执行：

```bash
docker compose up -d --build
```

默认自动初始化 MySQL、等待健康检查后启动后端和 Nginx 前端（支持 SSE 流式代理）。

## 上传 GitHub 前检查

- 不要提交 `.env`、日志、`target/`、`dist/`、`node_modules/` 或打包产物
- 真实密钥只放在本地环境变量、服务器环境变量或 CI/CD Secret 中
- 如果密钥曾经进入过 Git 提交历史，请先吊销并重新生成，再发布仓库
- 演示 SQL 里的账号仅用于本地体验，请勿作为生产账号使用
