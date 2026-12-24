-- 仅用于 benchmark.py 默认参数产生的独立 MySQL 测试库。投递为异步，稍后复查收件数。
SELECT worker, phase, COUNT(*) AS parts, SUM(total) AS txns, SUM(diffs) AS diffs
FROM recon_part WHERE merchant='M01' AND rev=80 GROUP BY worker,phase;

SELECT COUNT(*) AS actual_rows,
  SUM(category <> CASE WHEN MOD(CAST(SUBSTRING(txn,2) AS UNSIGNED),100)=0
    THEN 'AMOUNT_DIFF' ELSE 'MATCH' END) AS wrong_rows
FROM result_line WHERE merchant='M01' AND rev=80;

SELECT o.delivery, COUNT(*) AS events, COUNT(i.event_id) AS receipts
FROM event_outbox o LEFT JOIN event_inbox i USING(event_id)
WHERE o.merchant='M01' AND o.rev=80 GROUP BY o.delivery;
