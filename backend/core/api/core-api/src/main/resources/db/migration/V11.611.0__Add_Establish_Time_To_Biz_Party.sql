-- 往来单位（客户/供应商/物流）的「建档时间」—— 源系统的 createtime
--
-- 【为什么要这一列】
-- biz_party 原先只有 create_time，语义是「这行数据写进我们库的时间」。本系统有**外链同步**
-- 会批量导入历史档案，导入那一刻 create_time 全变成"今天"，与客户真实的建档日期无关。
-- 于是页面上按「新增日期」筛选，筛到的是**导入批次**而不是建档日期（2026-10-05 定位）。
--
-- 源接口 `cc.erp.bll.bas.customer.getlist` 返回的 `createtime` 才是真实建档时间，
-- 实测 1000/1000 非空（样例 2022-11-05 20:45:13）—— 与我们的 create_time 相差数年。
--
-- 【本列怎么填】
--   · 同步写入：sync-engine 的 core/master_sync.py 里 customer 的字段映射加了
--     ("createtime", "establish_time")，重跑一次客户同步即可回填历史。
--   · 手工建档的客户本列为空 —— 那种情况下 create_time 就是建档时间（两者一致），
--     前端可用 COALESCE(establish_time, create_time) 兜底展示。
ALTER TABLE biz_party ADD COLUMN IF NOT EXISTS establish_time TIMESTAMP;

COMMENT ON COLUMN biz_party.establish_time IS
    '往来单位建档时间（源系统 createtime；外链同步写入。手工建档时为空，此时 create_time 即为建档时间）';
