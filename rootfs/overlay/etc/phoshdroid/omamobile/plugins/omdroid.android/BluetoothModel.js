function parse(text) {
  try {
    if (typeof text !== "string" || text.length > 65536) return {}
    var value = JSON.parse(text)
    return value && value.schema === 1 && Array.isArray(value.devices) ? value : {}
  } catch (_) { return {} }
}
function fresh(snapshot, now) {
  return typeof snapshot.timestamp === "number" && isFinite(snapshot.timestamp)
    && now - snapshot.timestamp >= 0 && now - snapshot.timestamp < 15000
}
function flag(snapshot, key, now) {
  return fresh(snapshot, now) && typeof snapshot[key] === "boolean" ? snapshot[key] : null
}
function rows(snapshot, now) {
  if (!fresh(snapshot, now) || snapshot.permitted !== true || snapshot.enabled !== true) return []
  var result = [], seen = {}
  snapshot.devices.slice(0, 64).forEach(function(row) {
    if (!row || !/^[a-f0-9]{32}$/.test(row.id) || seen[row.id]
        || typeof row.name !== "string" || row.name.length > 128
        || /[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/.test(row.name)
        || typeof row.paired !== "boolean" || typeof row.connected !== "boolean"
        || typeof row.pairing !== "boolean") return
    if (!row.paired && !row.connected && !row.pairing
        && !(typeof row.seenAt === "number" && now - row.seenAt >= 0 && now - row.seenAt < 120000)) return
    seen[row.id] = true
    var connected = row.connected && !row.pairing
    result.push({address: row.id, name: row.name, deviceName: row.name, paired: row.paired,
      bonded: row.paired, trusted: false, connected: connected, pairing: row.pairing,
      state: row.pairing ? 3 : connected ? 1 : 0, batteryAvailable: false})
  })
  return result
}
if (typeof module !== "undefined") module.exports = {parse: parse, fresh: fresh, flag: flag, rows: rows}
