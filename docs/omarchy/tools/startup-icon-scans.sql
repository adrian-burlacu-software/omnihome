WITH boundary AS (
 SELECT min(CASE WHEN msg GLOB 'launch: decision start *' THEN ts-cast(substr(msg,24) AS integer)*1000000 END) start,
 min(CASE WHEN msg GLOB 'launch: ready marker *' THEN ts END) ready
 FROM android_logs WHERE tag='Phoshdroid'
)
SELECT 'icon_scan' result,(p.start_ts-b.start)/1e6 start_ms,(p.end_ts-b.start)/1e6 end_ms,
 p.start_ts>b.ready starts_after_ready, sum(s.dur)/1e6 cpu_ms
FROM process p JOIN thread t USING(upid) JOIN sched s USING(utid) CROSS JOIN boundary b
WHERE p.uid IN (SELECT uid FROM process WHERE name='com.phoshdroid.app')
 AND p.cmdline GLOB 'find /usr/share/icons *' AND p.start_ts>=b.start GROUP BY p.upid ORDER BY p.start_ts;
