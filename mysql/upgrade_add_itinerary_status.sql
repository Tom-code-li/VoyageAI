-- 已有数据库升级脚本：为 itinerary 表补充 status 字段以区分草稿与已保存行程
-- 全新初始化数据库时已包含在 mysql/init/01_schema.sql 中，无需重复执行
USE travel_assistant;

ALTER TABLE itinerary
  ADD COLUMN status VARCHAR(20) NOT NULL DEFAULT 'SAVED' COMMENT 'DRAFT or SAVED' AFTER city;
