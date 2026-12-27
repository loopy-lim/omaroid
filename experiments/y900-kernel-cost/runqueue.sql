WITH intervals AS (
    SELECT t.utid, t.tid, t.name, s.ts, s.dur, s.state, s.waker_utid,
           LEAD(s.ts) OVER timeline AS next_ts,
           LEAD(s.state) OVER timeline AS next_state
    FROM thread_state AS s JOIN thread AS t USING (utid)
    WHERE t.name IN ('Hyprland', 'weston', 'lorie', 'proot', 'make', 'cc1', 'cc1plus')
    WINDOW timeline AS (PARTITION BY t.utid ORDER BY s.ts, s.id)
), runs AS (
    SELECT *, CASE WHEN state = 'R+' THEN 'preempted'
                   WHEN waker_utid IS NOT NULL THEN 'woken'
                   ELSE 'other-runnable' END AS reason
    FROM intervals
    WHERE state IN ('R', 'R+') AND dur >= 0 AND next_state = 'Running' AND next_ts = ts + dur
)
SELECT utid, tid, name, reason, COUNT(*) AS samples,
       ROUND(PERCENTILE(dur, 50) / 1e6, 3) AS median_ms,
       ROUND(PERCENTILE(dur, 95) / 1e6, 3) AS p95_ms,
       ROUND(MAX(dur) / 1e6, 3) AS max_ms,
       SUM(dur * 120 > 1000000000) AS over_120hz_interval
FROM runs
GROUP BY utid, tid, name, reason
ORDER BY utid, reason;
