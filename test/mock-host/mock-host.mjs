#!/usr/bin/env node
/**
 * A Mizar v1 host that can be *driven*, for visual regression, UI tests and E2E.
 *
 * ONLY for mock/E2E testing. It is deliberately a stand-in for the desktop host:
 * it never runs a model, never touches a real session, and must not be mistaken
 * for a real host or used as a substitute for `:mizarkit:hostCheck` / a real
 * desktop smoke test.
 *
 * The real AGI Mizar host is a desktop application: it needs a model behind it, a
 * session on disk and a person asking for things. That is the wrong tool for
 * "does the process fold draw the streamed text" or "does the image lightbox
 * open a delivered file": the state is not reproducible, and the fixture is
 * whatever the operator happened to be doing.
 *
 * This mock speaks enough of protocol v1 for the phone to pair, connect, list
 * sessions, read a conversation, see pending interactions, stream a turn, replay
 * a journal, read a delivered file, and chart a usage overview -- and it can push
 * exactly the bytes/frames the test wants, when it wants them:
 *
 *   - **binary state frames** (magic `0x53`) in the one-byte-session-id envelope
 *     the host uses, with `snapshot` / `append` / `heartbeat` / `final` chosen per
 *     step and an interval that the test controls (the legacy-host fallback);
 *   - **narrative.v1** events (`narrative.update`, `narrative.answer`),
 *     `session.narrative` snapshots, `session.messages.narratives` and
 *     `session.backgroundTasks` / `session.goalPlan` (the current host contract);
 *   - **events** (`session.changed`, `turn.settled`, `approval.request`, ...);
 *   - **pending interactions** that can appear while the app is on screen;
 *   - a **six-engine catalog** (`dsh`, `claude`, `codex`, `opencode`, `grok`,
 *     `antigravity`) with `host.info.plugin.capabilities` including
 *     `narrative.v1` and `delegation.portal.v1`.
 *
 * The two generations coexist on purpose: the old fixtures/timeline keep their
 * exact bytes (`frames.json`) so existing tests stay green, while the new
 * `narrative-fixtures.json` drives the current host protocol.
 *
 * Zero dependencies on purpose, like `scripts/account-mock.mjs`: the workspace
 * has no npm install step for the Android repo, and a fixture tool that needs one
 * is a fixture tool nobody runs. The WebSocket server (handshake, frame parse,
 * text + binary send) is about a hundred lines and is the only non-obvious part.
 *
 * ## Running it
 *
 *   node test/mock-host/mock-host.mjs                 # http://0.0.0.0:19470
 *   node test/mock-host/mock-host.mjs --port 19470 --fixtures app/src/androidTest/assets/mock-host/fixtures.json
 *
 * From the emulator, the host machine's loopback is `10.0.2.2`, so a pairing deep
 * link is:
 *
 *   adb-5558 shell am start -a android.intent.action.VIEW \
 *     -d 'mizar://pair?h=10.0.2.2:19470&c=MOCK-1234&n=Mock%20Studio&v=1'
 *
 * A physical phone on the same Wi-Fi uses the machine's LAN address instead; no
 * `adb reverse` is needed either way (the emulator path is not a forward).
 *
 * ## Layout
 *
 * `fixtures.json` is the single source of truth for the legacy state-frame host and
 * is committed under `app/src/androidTest/assets/mock-host/` so the same file is
 * also readable by an instrumentation test (`MockHostFixturesTest`) that decodes
 * the fixtures with the production kit code. The mock host and the test cannot
 * drift.
 *
 * `narrative-fixtures.json` lives beside it and holds the `narrative.v1` host
 * catalog/plugin capabilities, engine-prefixed sessions, a settled snapshot, a
 * `session.messages` page (including a 64-bit `seq` literal), background tasks,
 * goal plan, a delegated child session, and a replayable narrative timeline.
 * By default the mock host loads `narrative-fixtures.json` from the directory of
 * `--fixtures`; override it with `--narrative-fixtures <file>`.
 *
 * `--emit-frames <file>` writes the legacy state frames the timeline produces,
 * base64 in JSON, for that test to decode with `StateFrameEnvelope.decode`.
 * Regenerate after editing the legacy timeline:
 *
 *   node test/mock-host/mock-host.mjs --emit-frames app/src/androidTest/assets/mock-host/frames.json
 *
 * ## Driving it
 *
 *   POST /ctl/push    {"type":"state", ...one timeline step...}   push one now
 *   POST /ctl/push    {"type":"narrative","segment":{...}}         push narrative.update now
 *   POST /ctl/push    {"type":"narrative-answer","segmentId":"...","delta":"...","full":false,"final":false}
 *   POST /ctl/play    {"steps":[...]}                             play a list now
 *   POST /ctl/play    {"timeline":"narrative"}                    play narrative-fixtures timeline
 *   POST /ctl/play    {"timeline":"fixtures"}                     play legacy fixtures timeline
 *   POST /ctl/play    {"timeline":"all"}                          play both timelines
 *   POST /ctl/pending {...PendingInteractions...}                 replace pending
 *   POST /ctl/engines {"availability":{"codex":{"connected":false}}} change engine availability
 *   POST /ctl/engines {"engines":[...]}                           replace engine catalog
 *   GET  /ctl/engines                                             current engines + capabilities
 *   POST /ctl/event   {"name":"session.changed","data":{...}}     push one event
 *   POST /ctl/drop                                                close every live socket (reconnect tests)
 *   POST /ctl/stash   {"bundles":[...]}                           serve these from the stash pull route
 *   POST /ctl/reset                                               forget pushed state
 *   GET  /health                                                 {"ok":true,...,"rpc":{...}}
 *
 * With `--autoplay`, the legacy timeline in the fixtures plays once when a phone
 * connects; `--autoplay-narrative` plays the narrative timeline instead. Without
 * either, nothing is pushed until `/ctl/play` asks. `--autoplay` is the mode a
 * screenshot session wants: pair, look, wait, capture.
 *
 * 64-bit integers in fixtures (for example `"seq": 1798025100803000001`) are
 * protected while parsing and re-emitted as raw JSON number literals, so JS
 * Number rounding/scientific notation never reaches the wire.
 */

import { createHash, randomUUID } from 'node:crypto'
import { existsSync, readFileSync, writeFileSync } from 'node:fs'
import { createServer } from 'node:http'
import { dirname, join } from 'node:path'
import { deflateSync } from 'node:zlib'

const PROTOCOL_VERSION = 1
const WS_PATH = '/mizar/v1/ws'
const HELLO_PATH = '/mizar/v1/hello'
const PAIR_PATH = '/mizar/v1/pair'

/** Session state wire codes, mirroring `protocol/states.json`. */
const STATES = {
  IDLE: 0,
  THINKING: 1,
  TOOL: 2,
  AWAITING_APPROVAL: 3,
  AWAITING_USER: 4,
  STREAM_NARRATION: 5,
  STREAM_FINAL: 6,
  SUBAGENT: 7,
  BACKGROUND: 8,
  FAILED: 9,
  EDITING: 10,
  COMPLETED: 11,
  PAUSED: 12,
  COMPACTING: 13,
  RETRYING: 14,
  QUEUED: 15,
}

/** State kinds, mirroring `SessionState.Kind`: which states carry text and which heartbeat. */
const CARRIES_TEXT = new Set(['STREAM_NARRATION', 'STREAM_FINAL'])
const TERMINAL = new Set(['COMPLETED', 'FAILED', 'PAUSED'])

/** Frame flags, mirroring `StateFrameFlag`. */
const FLAGS = { heartbeat: 0b0001, append: 0b0010, snapshot: 0b0100, final: 0b1000 }

// ── args ─────────────────────────────────────────────────────────────────────

function parseArgs(argv) {
  const args = {
    port: Number(process.env.MIZAR_MOCK_PORT ?? 19470),
    host: process.env.MIZAR_MOCK_HOST ?? '0.0.0.0',
    fixtures: 'app/src/androidTest/assets/mock-host/fixtures.json',
    narrativeFixtures: null,
    narrativeExplicit: false,
    autoplay: false,
    autoplayNarrative: false,
    emitFrames: null,
    quiet: false,
  }
  for (let i = 0; i < argv.length; i += 1) {
    const arg = argv[i]
    switch (arg) {
      case '--port':
        args.port = Number(argv[++i])
        break
      case '--host':
        args.host = argv[++i]
        break
      case '--fixtures':
        args.fixtures = argv[++i]
        break
      case '--narrative-fixtures':
        args.narrativeFixtures = argv[++i]
        args.narrativeExplicit = true
        break
      case '--autoplay':
        args.autoplay = true
        break
      case '--autoplay-narrative':
        args.autoplay = true
        args.autoplayNarrative = true
        break
      case '--quiet':
        args.quiet = true
        break
      case '--emit-frames':
        args.emitFrames = argv[++i]
        break
      case '--selftest':
        args.selftest = true
        break
      case '--help':
        console.log(
          'usage: mock-host.mjs [--port 19470] [--host 0.0.0.0] [--fixtures file] ' +
            '[--narrative-fixtures file] [--autoplay] [--autoplay-narrative] [--quiet] ' +
            '[--emit-frames file] [--selftest]',
        )
        process.exit(0)
        break
      default:
        throw new Error(`unknown argument: ${arg}`)
    }
  }
  return args
}

const args = parseArgs(process.argv.slice(2))
const log = (...parts) => {
  if (!args.quiet) console.log('mock-host:', ...parts)
}

// ── fixtures ─────────────────────────────────────────────────────────────────

/**
 * 64-bit JSON integers (`seq`, `anchorSeq`, ...) must stay exact on the wire.
 *
 * `JSON.parse` turns anything past `Number.MAX_SAFE_INTEGER` into an imprecise
 * double, and `JSON.stringify` would then print `1798025100803000000` or a
 * scientific notation literal. The committed fixture keeps the real JSON number
 * literal; before parsing we wrap every out-of-safe-range integer token in a
 * marker string, and when serializing responses we swap those markers back to
 * bare number literals. Regular integers/floats keep their normal JSON semantics.
 */
const RAW_INT_PREFIX = '@@MOCK_JSON_INT:'
const RAW_INT_SUFFIX = '@@'
const RAW_INT_PATTERN = /"@@MOCK_JSON_INT:(-?(?:0|[1-9]\d*))@@"/g
const MAX_SAFE_BIGINT = BigInt(Number.MAX_SAFE_INTEGER)
const MIN_SAFE_BIGINT = BigInt(Number.MIN_SAFE_INTEGER)

function protectBigJsonIntegers(text) {
  let out = ''
  let i = 0
  let inString = false
  while (i < text.length) {
    const ch = text[i]
    if (inString) {
      if (ch === '\\') {
        out += text.slice(i, i + 2)
        i += 2
        continue
      }
      if (ch === '"') inString = false
      out += ch
      i += 1
      continue
    }
    if (ch === '"') {
      inString = true
      out += ch
      i += 1
      continue
    }
    if (ch === '-' || (ch >= '0' && ch <= '9')) {
      const start = i
      if (ch === '-') i += 1
      while (i < text.length && text[i] >= '0' && text[i] <= '9') i += 1
      let isFloat = false
      if (text[i] === '.') {
        isFloat = true
        i += 1
        while (i < text.length && text[i] >= '0' && text[i] <= '9') i += 1
      }
      if (text[i] === 'e' || text[i] === 'E') {
        isFloat = true
        i += 1
        if (text[i] === '+' || text[i] === '-') i += 1
        while (i < text.length && text[i] >= '0' && text[i] <= '9') i += 1
      }
      const literal = text.slice(start, i)
      if (!isFloat) {
        let big = null
        try {
          big = BigInt(literal)
        } catch {
          big = null
        }
        if (big !== null && (big > MAX_SAFE_BIGINT || big < MIN_SAFE_BIGINT)) {
          out += JSON.stringify(`${RAW_INT_PREFIX}${literal}${RAW_INT_SUFFIX}`)
          continue
        }
      }
      out += literal
      continue
    }
    out += ch
    i += 1
  }
  return out
}

function parseFixtureText(text) {
  return JSON.parse(protectBigJsonIntegers(text))
}

/** Serialize JSON while restoring protected 64-bit integers as number literals. */
function stringifyJson(value) {
  return JSON.stringify(value).replace(RAW_INT_PATTERN, '$1')
}

const fixtures = parseFixtureText(readFileSync(args.fixtures, 'utf8'))

function narrativeFixturesPath() {
  if (args.narrativeFixtures) return args.narrativeFixtures
  return join(dirname(args.fixtures), 'narrative-fixtures.json')
}

const narrativeFixtureFile = narrativeFixturesPath()
let narrativeFixtures = null
if (existsSync(narrativeFixtureFile)) {
  narrativeFixtures = parseFixtureText(readFileSync(narrativeFixtureFile, 'utf8'))
} else if (args.narrativeExplicit) {
  throw new Error(`narrative fixtures not found: ${narrativeFixtureFile}`)
}

/**
 * Resolve the fixture placeholder timestamps.
 *
 * Fixtures are committed, but session rows and records want to look recent to the
 * app (`Format.relativeTime` reads the wall clock). Writing `"@now-5000"` keeps the
 * *shape* in the file and makes the value relative to the run, which is the only
 * way a committed fixture can say "five seconds ago" on every machine.
 */
function resolveTimestamps(value, now = Date.now()) {
  if (typeof value === 'string' && value.startsWith('@now')) {
    const offset = Number(value.slice(4) || '0')
    return now + offset
  }
  if (Array.isArray(value)) return value.map((entry) => resolveTimestamps(entry, now))
  if (value && typeof value === 'object') {
    const out = {}
    for (const [key, entry] of Object.entries(value)) out[key] = resolveTimestamps(entry, now)
    return out
  }
  return value
}

/** Default capabilities the current desktop host advertises to the phone. */
const DEFAULT_CAPABILITIES = [
  'narrative.v1',
  'delegation.portal.v1',
  'agent.skills.v1',
  'workspace.git.v1',
]

/** The six engines the current desktop host fronts, in picker order. */
const BUILTIN_ENGINES = [
  { id: 'dsh', label: 'DSH', connected: true },
  { id: 'claude', label: 'Claude Code', connected: true },
  { id: 'codex', label: 'Codex', connected: true },
  { id: 'opencode', label: 'OpenCode', connected: true },
  { id: 'grok', label: 'Grok', connected: true },
  { id: 'antigravity', label: 'Antigravity', connected: true },
]

function defaultEngineCatalog() {
  const fromNarrative = narrativeFixtures?.host?.engines
  if (Array.isArray(fromNarrative) && fromNarrative.length > 0) {
    return structuredClone(fromNarrative)
  }
  return structuredClone(BUILTIN_ENGINES)
}

function defaultPlugin() {
  const plugin = narrativeFixtures?.host?.plugin
  if (plugin && typeof plugin === 'object') {
    return {
      id: plugin.id ?? 'dsh-mizar',
      capabilities: Array.isArray(plugin.capabilities)
        ? structuredClone(plugin.capabilities)
        : [...DEFAULT_CAPABILITIES],
    }
  }
  return { id: 'dsh-mizar', capabilities: [...DEFAULT_CAPABILITIES] }
}

const engineCatalog = {
  defaults: defaultEngineCatalog(),
  current: defaultEngineCatalog(),
  plugin: defaultPlugin(),
}

/** Mutable host state: what a phone has seen and what the operator pushed. */
const state = {
  pending: structuredClone(fixtures.pending ?? { approvals: [], questions: [] }),
  messages: structuredClone(fixtures.messages),
  narratives: initialNarratives(),
  archived: new Set(),
  uploads: new Map(),
  nextUpload: 1,
  stash: { bundles: [] },
  rpc: {},
  connects: 0,
  hellos: 0,
  drops: 0,
  stashPulls: 0,
  stashAcks: 0,
  playTimer: null,
  playTimers: [],
  scriptPlaying: false,
  autoplayed: false,
  createdAt: Date.now(),
}

// ── narrative state ──────────────────────────────────────────────────────────

/** Build the mutable per-session narrative store from `narrative-fixtures.json`. */
function initialNarratives() {
  const map = new Map()
  if (!narrativeFixtures) return map

  const addEntry = (sessionId, entry) => {
    if (!sessionId || !entry?.snapshot) return
    const snapshot = structuredClone(entry.snapshot)
    const messages = entry.messages ? structuredClone(entry.messages) : null
    map.set(sessionId, {
      sessionId,
      revision: Number(snapshot.revision ?? 0),
      segments: structuredClone(snapshot.segments ?? []),
      activeAnswer: snapshot.activeAnswer ? structuredClone(snapshot.activeAnswer) : null,
      provenance:
        snapshot.provenance ?? messages?.provenance ?? entry.provenance ?? null,
      messages,
      backgroundTasks: entry.backgroundTasks ? structuredClone(entry.backgroundTasks) : null,
      goalPlan: entry.goalPlan ? structuredClone(entry.goalPlan) : null,
    })
  }

  addEntry(narrativeFixtures.sessionId, narrativeFixtures)
  if (narrativeFixtures.delegated) {
    addEntry(narrativeFixtures.delegated.sessionId, narrativeFixtures.delegated)
  }
  if (narrativeFixtures.narratives && typeof narrativeFixtures.narratives === 'object') {
    for (const [sessionId, entry] of Object.entries(narrativeFixtures.narratives)) {
      addEntry(sessionId, entry)
    }
  }
  return map
}

/** Current engine catalog; a per-request offline list can mark engines down without mutating state. */
function enginesFor({ offline = [] } = {}) {
  const engines = structuredClone(engineCatalog.current)
  const off = new Set(offline.filter(Boolean))
  if (off.size === 0) return engines
  return engines.map((engine) =>
    off.has(engine.id)
      ? { ...engine, connected: false, detail: engine.detail ?? 'disabled for this request' }
      : engine,
  )
}

function parseOfflineParam(url) {
  return [...url.searchParams.getAll('offline'), ...(url.searchParams.getAll('disabled') ?? [])]
    .flatMap((value) => value.split(','))
    .map((value) => value.trim())
    .filter(Boolean)
}

function currentCapabilities() {
  return [...(engineCatalog.plugin.capabilities ?? [])]
}

function ensureNarrativeEntry(sessionId) {
  let entry = state.narratives.get(sessionId)
  if (!entry) {
    entry = {
      sessionId,
      revision: 0,
      segments: [],
      activeAnswer: null,
      provenance: null,
      messages: null,
      backgroundTasks: null,
      goalPlan: null,
    }
    state.narratives.set(sessionId, entry)
  }
  return entry
}

function narrativeSegmentsFor(sessionId) {
  const entry = state.narratives.get(sessionId)
  if (!entry) return []
  return resolveTimestamps(structuredClone(entry.segments ?? []))
}

/** `session.narrative` result for one session. */
function narrativeSnapshotFor(sessionId) {
  const entry = state.narratives.get(sessionId)
  if (!entry) {
    return { sessionId, revision: 0, segments: [] }
  }
  const snapshot = {
    sessionId,
    revision: entry.revision ?? 0,
    segments: resolveTimestamps(structuredClone(entry.segments ?? [])),
  }
  if (entry.activeAnswer) {
    snapshot.activeAnswer = resolveTimestamps(structuredClone(entry.activeAnswer))
  }
  if (entry.provenance) snapshot.provenance = structuredClone(entry.provenance)
  return snapshot
}

function applyNarrativeUpdate(data) {
  const sessionId = data?.sessionId
  const segment = data?.segment
  if (!sessionId || !segment?.segmentId) return
  const entry = ensureNarrativeEntry(sessionId)
  const revision = Number.isFinite(Number(data.revision))
    ? Number(data.revision)
    : entry.revision + 1
  if (revision < entry.revision) return
  entry.revision = revision
  if (entry.activeAnswer && entry.activeAnswer.segmentId !== segment.segmentId) {
    entry.activeAnswer = null
  }
  const index = entry.segments.findIndex((item) => item.segmentId === segment.segmentId)
  const cloned = structuredClone(segment)
  if (index >= 0) entry.segments[index] = cloned
  else entry.segments.push(cloned)
  if (data.provenance) entry.provenance = structuredClone(data.provenance)
}

function applyNarrativeAnswer(data) {
  const sessionId = data?.sessionId
  const segmentId = data?.segmentId
  if (!sessionId || !segmentId) return
  const entry = ensureNarrativeEntry(sessionId)
  const delta =
    typeof data.delta === 'string'
      ? data.delta
      : typeof data.text === 'string'
        ? data.text
        : typeof data.full === 'string'
          ? data.full
          : ''
  const full =
    typeof data.full === 'boolean'
      ? data.full
      : typeof data.full === 'string' && data.full.length > 0
        ? true
        : false
  const final = Boolean(data.final)
  const same = entry.activeAnswer?.segmentId === segmentId
  const previous = same ? (entry.activeAnswer.text ?? entry.activeAnswer.delta ?? '') : ''
  entry.activeAnswer = {
    segmentId,
    ...(data.turn !== undefined && data.turn !== null ? { turn: data.turn } : {}),
    text: full ? delta : `${previous}${delta}`,
    final,
  }
}

function applyNarrativeEvent(name, data) {
  if (!data || typeof data !== 'object') return
  if (name === 'narrative.update') applyNarrativeUpdate(data)
  else if (name === 'narrative.answer') applyNarrativeAnswer(data)
}

function narrativeTimelineSteps() {
  return narrativeFixtures?.timeline ?? []
}

// ── protocol payloads ────────────────────────────────────────────────────────

const welcome = (engine = fixtures.host.engine ?? undefined) => ({
  v: PROTOCOL_VERSION,
  type: 'welcome',
  hostId: fixtures.host.hostId,
  hostName: fixtures.host.hostName,
  protocolVersion: PROTOCOL_VERSION,
  home: fixtures.host.home,
  deviceId: fixtures.pairing.deviceId,
  engine: engine ?? undefined,
})

const ok = (id, result) => ({ v: PROTOCOL_VERSION, type: 'ok', id, result })
const failure = (id, code, message, retryable = false) => ({
  v: PROTOCOL_VERSION,
  type: 'error',
  id,
  code,
  message,
  retryable,
})
const event = (name, data) => ({ v: PROTOCOL_VERSION, type: 'event', event: name, data })

/** `session.list`'s rows, with the relative timestamps resolved for this run. */
function allSessions() {
  const raw = [...(fixtures.sessions ?? []), ...(narrativeFixtures?.sessions ?? [])]
  const seen = new Set()
  return raw.filter((row) => {
    if (!row?.sessionId || seen.has(row.sessionId)) return false
    seen.add(row.sessionId)
    return true
  })
}

/** `session.list`'s rows, with the relative timestamps resolved for this run. */
function sessions(connection = null) {
  const now = Date.now()
  const resolved = resolveTimestamps(allSessions(), now)
  const scoped = connection?.engine
    ? resolved.filter((row) => {
        const prefix = row.sessionId.includes(':') ? row.sessionId.split(':')[0] : null
        if (row.engine) return row.engine === connection.engine
        if (prefix) return prefix === connection.engine
        return connection.engine === 'dsh'
      })
    : resolved
  return scoped.filter((row) => !state.archived.has(row.sessionId)).map((row) => ({
    sessionId: row.sessionId,
    updatedAt: row.updatedAt,
    running: Boolean(row.running),
    blank: Boolean(row.blank),
    agentAvailable: row.agentAvailable !== false,
    ...(row.cwd ? { cwd: row.cwd } : {}),
    ...(row.parentSessionId ? { parentSessionId: row.parentSessionId } : {}),
    ...(row.origin ? { origin: row.origin } : {}),
    ...(row.engine ? { engine: row.engine } : {}),
    ...(row.title ? { title: row.title } : {}),
    ...(row.source ? { source: row.source } : {}),
    ...(row.model ? { model: row.model } : {}),
    ...(row.turnStartedAt ? { turnStartedAt: row.turnStartedAt } : {}),
    ...(row.provenance ? { provenance: structuredClone(row.provenance) } : {}),
  }))
}

/** `session.messages`, with record times resolved for this run. */
function messagesFor(sessionId) {
  const entry = state.narratives.get(sessionId)
  const narratives = narrativeSegmentsFor(sessionId)
  const provenance = entry?.provenance ? structuredClone(entry.provenance) : null

  // New narrative fixtures carry their own record page (with a 64-bit `seq`).
  const narrativeMessages = entry?.messages
  if (narrativeMessages?.sessionId === sessionId) {
    const records = resolveTimestamps(structuredClone(narrativeMessages.records ?? []))
    return {
      sessionId,
      asOfSeq: narrativeMessages.asOfSeq ?? null,
      records,
      hasMore: Boolean(narrativeMessages.hasMore),
      ...(narrativeMessages.context ? { context: resolveTimestamps(structuredClone(narrativeMessages.context)) } : {}),
      narratives,
      ...(provenance ? { provenance } : {}),
    }
  }

  // The legacy fixtures page, still served byte-for-byte with narratives attached.
  const fixture = fixtures.messages
  if (fixture.sessionId === sessionId) {
    const records = resolveTimestamps(structuredClone(state.messages.records))
    return {
      sessionId,
      asOfSeq: state.messages.asOfSeq ?? null,
      records,
      hasMore: Boolean(fixture.hasMore),
      ...(fixture.context ? { context: fixture.context } : {}),
      narratives,
      ...(provenance ? { provenance } : {}),
    }
  }

  return {
    sessionId,
    asOfSeq: null,
    records: [],
    hasMore: false,
    narratives,
    ...(provenance ? { provenance } : {}),
  }
}

function backgroundTasksFor(sessionId) {
  const entry = state.narratives.get(sessionId)
  const fixture = entry?.backgroundTasks
  if (fixture) {
    return {
      sessionId,
      tasks: resolveTimestamps(structuredClone(fixture.tasks ?? [])),
    }
  }
  return { sessionId, tasks: [] }
}

function goalPlanFor(sessionId) {
  const entry = state.narratives.get(sessionId)
  const fixture = entry?.goalPlan
  if (fixture) {
    return {
      sessionId,
      goal: resolveTimestamps(structuredClone(fixture.goal ?? null)),
      plan: resolveTimestamps(structuredClone(fixture.plan ?? null)),
    }
  }
  return { sessionId, goal: null, plan: null }
}

function pendingInteractions() {
  return {
    approvals: state.pending.approvals ?? [],
    questions: state.pending.questions ?? [],
  }
}

/**
 * The image `file.read` hands out.
 *
 * Generated rather than committed: a gradient exercises the lightbox's loading,
 * decoding and aspect handling without putting a binary in the repository, and its
 * size is whatever the fixture asks for. A real valueless 1x1 PNG would tell the
 * lightbox nothing.
 */
function gradientPng(width, height) {
  const stride = width * 3 + 1
  const raw = Buffer.alloc(stride * height)
  for (let y = 0; y < height; y += 1) {
    const row = y * stride
    raw[row] = 0 // filter: none
    for (let x = 0; x < width; x += 1) {
      const at = row + 1 + x * 3
      raw[at] = Math.round(24 + (175 * x) / Math.max(1, width - 1))
      raw[at + 1] = Math.round(32 + (150 * y) / Math.max(1, height - 1))
      raw[at + 2] = Math.round(64 + (120 * (x + y)) / Math.max(1, width + height - 2))
    }
  }
  const chunks = [Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a])]
  const chunk = (type, data) => {
    const length = Buffer.alloc(4)
    length.writeUInt32BE(data.length, 0)
    const body = Buffer.concat([Buffer.from(type, 'ascii'), data])
    const crc = Buffer.alloc(4)
    crc.writeUInt32BE(crc32(body) >>> 0, 0)
    chunks.push(length, body, crc)
  }
  const header = Buffer.alloc(13)
  header.writeUInt32BE(width, 0)
  header.writeUInt32BE(height, 4)
  header[8] = 8 // bit depth
  header[9] = 2 // colour type: truecolour
  chunk('IHDR', header)
  chunk('IDAT', deflateSync(raw))
  chunk('IEND', Buffer.alloc(0))
  return Buffer.concat(chunks)
}

/** CRC-32, for the PNG chunks above. */
const CRC_TABLE = (() => {
  const table = new Int32Array(256)
  for (let n = 0; n < 256; n += 1) {
    let c = n
    for (let k = 0; k < 8; k += 1) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1
    table[n] = c
  }
  return table
})()
function crc32(buffer) {
  let c = -1
  for (const byte of buffer) c = CRC_TABLE[(c ^ byte) & 0xff] ^ (c >>> 8)
  return c ^ -1
}

/** The bytes of one fixture file, or `null` when the path is not in the fixture. */
function fileBytes(path) {
  const file = (fixtures.files ?? []).find((entry) => entry.path === path)
  if (!file) return null
  if (file.image) {
    const [width, height] = (file.image.match(/(\d+)x(\d+)/) ?? []).slice(1).map(Number)
    return gradientPng(width || 640, height || 400)
  }
  return Buffer.from(file.text ?? `contents of ${path}\n`, 'utf8')
}

// ── state-frame encoding ─────────────────────────────────────────────────────

/** One state frame, as the 13-byte header plus UTF-8 body. */
function encodeStateFrame({ state: stateName, interval = 1, textSeq = 0, flags = [], text = '' }) {
  const code = STATES[stateName]
  if (code === undefined) throw new Error(`unknown state: ${stateName}`)
  let bits = 0
  for (const flag of flags) {
    const bit = FLAGS[flag]
    if (bit === undefined) throw new Error(`unknown state flag: ${flag}`)
    bits |= bit
  }
  const carriesText = CARRIES_TEXT.has(stateName)
  const body = carriesText && (flags.includes('append') || flags.includes('snapshot'))
    ? Buffer.from(text, 'utf8')
    : Buffer.alloc(0)
  if (body.length > 0xffff) throw new Error('state text does not fit the u16 length')
  const frame = Buffer.alloc(13 + body.length)
  frame[0] = 0x53
  frame[1] = code
  frame[2] = bits
  frame.writeUInt32BE(interval >>> 0, 3)
  frame.writeUInt32BE(textSeq >>> 0, 7)
  frame.writeUInt16BE(body.length, 11)
  body.copy(frame, 13)
  return frame
}

/** The socket envelope: one-byte session-id length, the id, then the frame. */
function encodeStateEnvelope(sessionId, step) {
  const id = Buffer.from(sessionId, 'utf8')
  if (id.length > 255) throw new Error('session id does not fit the one-byte prefix')
  return Buffer.concat([Buffer.from([id.length]), id, encodeStateFrame(step)])
}

/** The interval's text so far, so an `append` with `"textSeq":"auto"` lands where it must. */
const intervalText = new Map()
function resolveTextSeq(sessionId, step) {
  const key = `${sessionId}#${step.interval ?? 1}`
  const snapshot = step.flags?.includes('snapshot')
  const text = step.text ?? ''
  const bytes = Buffer.byteLength(text, 'utf8')
  // The track is updated even when the step declares its own seq: the next append
  // still has to land after this text.
  const previous = snapshot ? 0 : (intervalText.get(key) ?? 0)
  if (snapshot) intervalText.set(key, bytes)
  else if (step.flags?.includes('append')) intervalText.set(key, previous + bytes)
  return step.textSeq === 'auto' ? previous : (step.textSeq ?? 0)
}

/** Which steps the timeline is made of, for `--emit-frames` and for validation. */
const frameSteps = (fixtures.timeline ?? []).filter((step) => step.type === 'state')

// ── WebSocket: handshake, framing, sending ───────────────────────────────────

/** Upgrade an HTTP request; returns a connection object, or `null` when it is not a WS upgrade. */
function acceptWebSocket(request, socket, head) {
  const key = request.headers['sec-websocket-key']
  if (!key) {
    socket.destroy()
    return null
  }
  const accept = createHash('sha1')
    .update(`${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11`)
    .digest('base64')
  socket.write(
    'HTTP/1.1 101 Switching Protocols\r\n' +
      'Upgrade: websocket\r\n' +
      'Connection: Upgrade\r\n' +
      `Sec-WebSocket-Accept: ${accept}\r\n\r\n`,
  )
  const connection = { socket, buffer: Buffer.alloc(0), open: true, id: randomUUID() }
  socket.on('data', (chunk) => {
    connection.buffer = Buffer.concat([connection.buffer, chunk])
    for (;;) {
      const parsed = readFrame(connection.buffer)
      if (!parsed) break
      connection.buffer = connection.buffer.subarray(parsed.consumed)
      handleFrame(connection, parsed)
    }
  })
  socket.on('close', () => {
    connection.open = false
    clients.delete(connection)
    log(`client ${connection.id.slice(0, 8)} disconnected (${clients.size} left)`)
  })
  socket.on('error', () => {
    connection.open = false
    clients.delete(connection)
  })
  if (head?.length) socket.emit('data', head)
  return connection
}

/** Parse one client frame (always masked); `null` when more bytes are needed. */
function readFrame(buffer) {
  if (buffer.length < 2) return null
  const opcode = buffer[0] & 0x0f
  const masked = (buffer[1] & 0x80) !== 0
  let length = buffer[1] & 0x7f
  let offset = 2
  if (length === 126) {
    if (buffer.length < offset + 2) return null
    length = buffer.readUInt16BE(offset)
    offset += 2
  } else if (length === 127) {
    if (buffer.length < offset + 8) return null
    length = Number(buffer.readBigUInt64BE(offset))
    offset += 8
  }
  const maskBytes = masked ? 4 : 0
  if (buffer.length < offset + maskBytes + length) return null
  let payload = buffer.subarray(offset + maskBytes, offset + maskBytes + length)
  if (masked) {
    const mask = buffer.subarray(offset, offset + 4)
    const unmasked = Buffer.alloc(length)
    for (let i = 0; i < length; i += 1) unmasked[i] = payload[i] ^ mask[i % 4]
    payload = unmasked
  }
  return { opcode, payload, consumed: offset + maskBytes + length }
}

function writeWsFrame(socket, opcode, payload) {
  let header
  if (payload.length < 126) {
    header = Buffer.from([0x80 | opcode, payload.length])
  } else if (payload.length < 0x10000) {
    header = Buffer.alloc(4)
    header[0] = 0x80 | opcode
    header[1] = 126
    header.writeUInt16BE(payload.length, 2)
  } else {
    header = Buffer.alloc(10)
    header[0] = 0x80 | opcode
    header[1] = 127
    header.writeBigUInt64BE(BigInt(payload.length), 2)
  }
  socket.write(Buffer.concat([header, payload]))
}

function sendText(connection, frame) {
  if (!connection.open) return
  writeWsFrame(connection.socket, 0x1, Buffer.from(stringifyJson(frame), 'utf8'))
}

function sendBinary(connection, bytes) {
  if (!connection.open) return
  writeWsFrame(connection.socket, 0x2, bytes)
}

function handleFrame(connection, { opcode, payload }) {
  switch (opcode) {
    case 0x1:
      handleText(connection, payload.toString('utf8'))
      break
    case 0x8:
      connection.open = false
      connection.socket.end()
      break
    case 0x9:
      writeWsFrame(connection.socket, 0xa, payload)
      break
    default:
      // Binary from the client is not part of v1; ignore it rather than close.
      break
  }
}

/** Big integers in fixtures use a string marker the serializer restores as bare numbers. */
function rawSeqValue(value) {
  if (typeof value === 'string' && value.startsWith(RAW_INT_PREFIX) && value.endsWith(RAW_INT_SUFFIX)) {
    return BigInt(value.slice(RAW_INT_PREFIX.length, -RAW_INT_SUFFIX.length))
  }
  return BigInt(value ?? 0)
}

function rawSeqToken(value) {
  return `${RAW_INT_PREFIX}${value}${RAW_INT_SUFFIX}`
}

/** Record a prompt in the session's message page so the client's post-send re-read finds it. */
function recordPrompt(sessionId, text) {
  const promptText = typeof text === 'string' ? text : ''
  if (!promptText) return
  const now = Date.now()
  const append = (page) => {
    const records = page.records ?? (page.records = [])
    let turn = 0
    for (const record of records) {
      const value = Number(record?.data?.turn)
      if (Number.isFinite(value) && value > turn) turn = value
    }
    const next = rawSeqValue(page.asOfSeq) + 1n
    const nextTurn = turn + 1
    records.push({ type: 'turn/start', seq: rawSeqToken(next), time: now, data: { turn: nextTurn } })
    records.push({
      type: 'user/message',
      seq: rawSeqToken(next + 1n),
      time: now + 1,
      data: { turn: nextTurn, source: { kind: 'user' }, message: { content: [{ type: 'text', text: promptText }] } },
    })
    page.asOfSeq = rawSeqToken(next + 1n)
  }
  if (sessionId === fixtures.messages?.sessionId) append(state.messages)
  const entry = state.narratives.get(sessionId)
  if (entry?.messages?.sessionId === sessionId) append(entry.messages)
}

/** Route one client JSON frame: the handshake, or one correlated method call. */
function handleText(connection, text) {
  let frame
  try {
    frame = JSON.parse(text)
  } catch {
    log('client sent invalid JSON; ignoring')
    return
  }
  if (frame.type === 'hello') {
    state.hellos += 1
    const engine = frame.engine ?? fixtures.host.engine ?? null
    connection.engine = engine ?? null
    connection.locale = typeof frame.locale === 'string' ? frame.locale : null
    log(`hello from device ${connection.id.slice(0, 8)} (token ${String(frame.token).slice(0, 8)}..., engine ${frame.engine ?? '-'}, locale ${frame.locale ?? '-'})`)
    sendText(connection, welcome(engine ?? undefined))
    return
  }
  const id = frame.id ?? null
  const method = String(frame.type ?? 'unknown')
  state.rpc[method] = (state.rpc[method] ?? 0) + 1
  log(`rpc ${method}`)
  const reply = answer(connection, frame)
  if (!reply) {
    sendText(connection, failure(id, 'NOT_IMPLEMENTED', `the mock host does not implement ${frame.type}`))
    return
  }
  sendText(connection, ok(id, reply))
}

/** One method's result. `null` means "not implemented". */
function answer(connection, frame) {
  const payload = frame.payload ?? {}
  switch (frame.type) {
    case 'session.list':
      return { items: sessions(connection) }
    case 'workspace.list':
      return { items: fixtures.workspaces ?? [] }
    case 'session.messages':
      return messagesFor(payload.sessionId)
    case 'session.narrative':
      return narrativeSnapshotFor(payload.sessionId)
    case 'session.backgroundTasks':
      return backgroundTasksFor(payload.sessionId)
    case 'session.goalPlan':
      return goalPlanFor(payload.sessionId)
    case 'session.refresh':
      return {
        messages: messagesFor(payload.sessionId),
        stats: fixtures.stats ?? null,
        pending: pendingInteractions(),
      }
    case 'session.stats':
      return { sessionId: payload.sessionId, asOfSeq: fixtures.messages?.asOfSeq ?? null, stats: fixtures.stats ?? null }
    case 'session.sync':
      return {
        items: (payload.items ?? []).map((item) => ({
          sessionId: item.sessionId,
          messages: messagesFor(item.sessionId),
        })),
      }
    case 'session.stream':
      return { ...fixtures.stream, sessionId: payload.sessionId ?? fixtures.stream?.sessionId }
    case 'session.prompt': {
      recordPrompt(payload.sessionId, payload.text)
      const narrativeSession = narrativeFixtures?.sessionId ?? null
      const playsNarrative = Boolean(args.autoplayNarrative) && narrativeSession !== null
      const matchesTimeline =
        !playsNarrative || payload.sessionId == null || payload.sessionId === narrativeSession
      if (fixtures.autoplayOnPrompt && matchesTimeline) playTimeline({ onlyOnce: false })
      return { accepted: true, requestId: randomUUID() }
    }
    case 'session.create':
      return { sessionId: fixtures.sessions?.[0]?.sessionId ?? 'mock-session-1', agentPreset: null }
    case 'session.cancel':
      return { accepted: true, requestId: randomUUID() }
    case 'session.archive':
      state.archived.add(payload.sessionId)
      return { archived: true }
    case 'interactions.pending':
      return pendingInteractions()
    case 'approval.answer':
      state.pending.approvals = (state.pending.approvals ?? []).filter(
        (item) => item.requestId !== payload.requestId,
      )
      return { accepted: true }
    case 'question.answer':
      state.pending.questions = (state.pending.questions ?? []).filter(
        (item) => item.callId !== payload.callId,
      )
      return { accepted: true }
    case 'push.presence':
    case 'push.unregister':
    case 'session.model.set':
    case 'session.permission.set':
    case 'session.rename':
      return { accepted: true }
    case 'upload.capabilities':
      return {
        chunkBytes: 4,
        imageBytes: 1048576,
        fileBytes: 2097152,
        promptBytes: 4194304,
        attachments: 4,
        images: 2,
        expiresSeconds: 3600,
        imageMediaTypes: ['image/png', 'image/jpeg', 'image/webp', 'image/gif'],
        sha256: true,
      }
    case 'upload.begin': {
      const uploadId = `upload-${state.nextUpload++}`
      const byteSize = Number(payload.byteSize ?? 0)
      if (!(byteSize > 0) || typeof payload.kind !== 'string' || typeof payload.name !== 'string') return null
      state.uploads.set(uploadId, {
        kind: payload.kind,
        name: payload.name,
        mediaType: payload.mediaType ?? 'application/octet-stream',
        byteSize,
        chunks: [],
      })
      return { uploadId, chunkBytes: 4 }
    }
    case 'upload.chunk': {
      const upload = state.uploads.get(payload.uploadId)
      if (!upload) return null
      const index = Number(payload.index ?? -1)
      if (!Number.isInteger(index) || index !== upload.chunks.length) return null
      const bytes = Buffer.from(String(payload.data ?? ''), 'base64')
      upload.chunks.push(bytes)
      return { received: index + 1 }
    }
    case 'upload.finish': {
      const upload = state.uploads.get(payload.uploadId)
      if (!upload) return null
      const bytes = Buffer.concat(upload.chunks).length
      if (bytes !== upload.byteSize) return null
      return {
        attachmentId: `att-${payload.uploadId}`,
        kind: upload.kind,
        name: upload.name,
        mediaType: upload.mediaType,
        byteSize: upload.byteSize,
      }
    }
    case 'upload.abort':
      state.uploads.delete(payload.uploadId)
      return { aborted: true }
    case 'session.workspaceGitDetail':
      return {
        sessionId: payload.sessionId,
        detail: {
          branch: 'main',
          detached: false,
          head: 'abc1234',
          files: 1,
          additions: 2,
          deletions: 1,
          truncated: false,
          entries: [
            { path: 'src/PairingUri.kt', status: 'modified', additions: 2, deletions: 1, isBinary: false },
          ],
        },
      }
    case 'session.workspaceGitDiff':
      if (payload.path !== 'src/PairingUri.kt') return { sessionId: payload.sessionId, diff: null }
      return {
        sessionId: payload.sessionId,
        diff: {
          path: 'src/PairingUri.kt',
          status: 'modified',
          additions: 2,
          deletions: 1,
          isBinary: false,
          truncated: false,
          patch: '@@ -1,2 +1,2 @@\n-old value\n+new value\n',
        },
      }
    case 'host.info':
      return {
        hostId: fixtures.host.hostId,
        hostName: fixtures.host.hostName,
        home: fixtures.host.home,
        protocolVersion: PROTOCOL_VERSION,
        desktop: { os: process.platform === 'darwin' ? 'macOS' : process.platform, client: 'AGI Mizar (mock)' },
        engines: enginesFor({ offline: Array.isArray(payload.offline) ? payload.offline : [] }),
        engine: connection?.engine ?? fixtures.host.engine ?? null,
        plugin: {
          id: engineCatalog.plugin.id ?? 'dsh-mizar',
          capabilities: currentCapabilities(),
        },
      }
    case 'model.catalog':
      return fixtures.models ?? { defaultSelection: null, providers: [] }
    case 'permissions.catalog':
      return fixtures.permissions ?? { options: [], defaults: [], defaultPreset: '' }
    case 'usage.overview':
      return fixtures.usage ?? { sessions: 0, days: [] }
    case 'file.stat': {
      const file = (fixtures.files ?? []).find((entry) => entry.path === payload.path)
      if (!file) return null
      const bytes = fileBytes(payload.path) ?? Buffer.alloc(0)
      return {
        path: file.path,
        name: file.name ?? file.path.split('/').pop(),
        byteSize: bytes.length,
        modifiedAt: Date.now() - 60_000,
        mediaType: file.mediaType ?? 'application/octet-stream',
        previewable: file.previewable !== false,
      }
    }
    case 'file.read': {
      const bytes = fileBytes(payload.path)
      if (!bytes) return null
      const offset = Math.max(0, Number(payload.offset ?? 0))
      const length = Math.max(1, Number(payload.length ?? 256 * 1024))
      const slice = bytes.subarray(offset, Math.min(bytes.length, offset + length))
      return {
        offset,
        length: slice.length,
        byteSize: bytes.length,
        data: slice.toString('base64'),
        eof: offset + slice.length >= bytes.length,
      }
    }
    default:
      return null
  }
}

// ── pushing timeline steps ───────────────────────────────────────────────────

const clients = new Set()

function defaultSessionId() {
  return fixtures.stream?.sessionId ?? fixtures.sessions?.[0]?.sessionId
}

function narrativeTimelineSessionId() {
  return narrativeFixtures?.sessionId ?? defaultSessionId()
}

function pushNarrativeUpdate(step) {
  const sessionId = step.sessionId ?? narrativeTimelineSessionId()
  const entry = state.narratives.get(sessionId)
  const revision = Number.isFinite(Number(step.revision))
    ? Number(step.revision)
    : (entry?.revision ?? 0) + 1
  const segment = resolveTimestamps(structuredClone(step.segment ?? {}), Date.now())
  const data = {
    sessionId,
    revision,
    segment,
    ...(step.provenance ? { provenance: structuredClone(step.provenance) } : {}),
  }
  applyNarrativeUpdate(data)
  for (const connection of clients) sendText(connection, event('narrative.update', data))
  log(`narrative.update ${sessionId} rev=${revision} segment=${segment.segmentId} phase=${segment.phase} -> ${clients.size} client(s)`)
}

function pushNarrativeAnswer(step) {
  const sessionId = step.sessionId ?? narrativeTimelineSessionId()
  const full =
    typeof step.full === 'string' ? step.full.length > 0 : Boolean(step.full)
  const delta =
    typeof step.delta === 'string'
      ? step.delta
      : typeof step.full === 'string'
        ? step.full
        : ''
  const data = {
    sessionId,
    segmentId: step.segmentId,
    ...(step.turn !== undefined && step.turn !== null ? { turn: step.turn } : {}),
    delta,
    full,
    final: Boolean(step.final),
  }
  applyNarrativeAnswer(data)
  for (const connection of clients) sendText(connection, event('narrative.answer', data))
  log(`narrative.answer ${sessionId} segment=${data.segmentId} delta=${JSON.stringify(delta).slice(0, 60)} full=${data.full} final=${data.final} -> ${clients.size} client(s)`)
}

/** Push one step of the scripted timeline to every connected phone. */
function pushStep(step) {
  const sessionId = step.sessionId ?? defaultSessionId()
  switch (step.type) {
    case 'state': {
      const textSeq = step.flags?.includes('append') || step.flags?.includes('snapshot')
        ? resolveTextSeq(sessionId, step)
        : 0
      const bytes = encodeStateEnvelope(sessionId, { ...step, textSeq })
      for (const connection of clients) sendBinary(connection, bytes)
      log(`state ${step.state} interval=${step.interval ?? 1} flags=${(step.flags ?? []).join('+') || '-'} text=${JSON.stringify(step.text ?? '').slice(0, 60)} -> ${clients.size} client(s)`)
      break
    }
    case 'narrative':
    case 'narrative-update':
    case 'narrative.update': {
      pushNarrativeUpdate(step)
      break
    }
    case 'narrative-answer':
    case 'narrative.answer': {
      pushNarrativeAnswer(step)
      break
    }
    case 'event': {
      const data = step.data ?? {}
      applyNarrativeEvent(step.name, data)
      for (const connection of clients) sendText(connection, event(step.name, data))
      log(`event ${step.name} -> ${clients.size} client(s)`)
      break
    }
    case 'pending': {
      state.pending = step.pending ?? { approvals: [], questions: [] }
      for (const connection of clients) {
        sendText(connection, event('approval.request', { sessionId }))
        sendText(connection, event('question.request', { sessionId }))
      }
      log(`pending set: ${pendingInteractions().approvals.length} approval(s), ${pendingInteractions().questions.length} question(s)`)
      break
    }
    case 'messages': {
      state.messages = step.messages
      for (const connection of clients) sendText(connection, event('session.changed', { sessionId, running: false }))
      log('messages fixture replaced')
      break
    }
    default:
      log(`ignoring unknown timeline step type: ${step.type}`)
      break
  }
}

/** Play a list of steps, `afterMs` apart, in order. */
function playSteps(steps) {
  stopTimeline()
  intervalText.clear()
  state.scriptPlaying = true
  let elapsed = 0
  for (const step of steps) {
    elapsed += Number(step.afterMs ?? 0)
    const timer = setTimeout(() => {
      pushStep(step)
      if (step === steps[steps.length - 1]) {
        state.scriptPlaying = false
        log('timeline finished')
      }
    }, elapsed)
    state.playTimers.push(timer)
    state.playTimer = timer
  }
  log(`timeline: ${steps.length} step(s) over ${elapsed} ms`)
}

function stopTimeline() {
  for (const timer of state.playTimers ?? []) clearTimeout(timer)
  if (state.playTimer) clearTimeout(state.playTimer)
  state.playTimers = []
  state.playTimer = null
  state.scriptPlaying = false
}

function playTimeline({ onlyOnce = true } = {}) {
  if (onlyOnce && state.autoplayed) return
  state.autoplayed = true
  playSteps(args.autoplayNarrative ? narrativeTimelineSteps() : fixtures.timeline ?? [])
}

function timelineStepsFor(name) {
  switch (name) {
    case 'narrative':
      return narrativeTimelineSteps()
    case 'legacy':
    case 'fixtures':
      return fixtures.timeline ?? []
    case 'all':
      return [...(fixtures.timeline ?? []), ...narrativeTimelineSteps()]
    default:
      return null
  }
}

// ── HTTP: identity, pairing, control ─────────────────────────────────────────

function readBody(request) {
  return new Promise((resolve, reject) => {
    const chunks = []
    request.on('data', (chunk) => chunks.push(chunk))
    request.on('end', () => {
      const body = Buffer.concat(chunks).toString('utf8').trim()
      if (!body) {
        resolve({})
        return
      }
      try {
        resolve(JSON.parse(body))
      } catch (error) {
        reject(error)
      }
    })
    request.on('error', reject)
  })
}

function json(response, status, body) {
  const text = stringifyJson(body)
  response.writeHead(status, {
    'content-type': 'application/json; charset=utf-8',
    'content-length': Buffer.byteLength(text),
    'access-control-allow-origin': '*',
  })
  response.end(text)
}

const server = createServer(async (request, response) => {
  const url = new URL(request.url ?? '/', `http://${request.headers.host ?? 'localhost'}`)
  try {
    if (request.method === 'GET' && url.pathname === HELLO_PATH) {
      json(response, 200, {
        hostId: fixtures.host.hostId,
        hostName: fixtures.host.hostName,
        protocolVersion: PROTOCOL_VERSION,
        pairingOpen: true,
        paired: false,
        engines: enginesFor({ offline: parseOfflineParam(url) }),
        plugin: { id: engineCatalog.plugin.id ?? 'dsh-mizar', capabilities: currentCapabilities() },
      })
      return
    }
    if (request.method === 'POST' && url.pathname === PAIR_PATH) {
      const body = await readBody(request)
      const expected = fixtures.pairing.code
      if (body.code !== expected) {
        json(response, 401, { error: 'PAIRING_CODE_INVALID' })
        log(`pair refused: ${JSON.stringify(body.code)} != ${expected}`)
        return
      }
      json(response, 200, {
        deviceToken: fixtures.pairing.deviceToken,
        deviceId: fixtures.pairing.deviceId,
        hostId: fixtures.host.hostId,
        hostName: fixtures.host.hostName,
        protocolVersion: PROTOCOL_VERSION,
      })
      log(`paired a device with code ${expected}`)
      return
    }
    if (request.method === 'GET' && url.pathname === '/health') {
      json(response, 200, {
        ok: true,
        host: `${args.host}:${args.port}`,
        clients: clients.size,
        pairingCode: fixtures.pairing.code,
        timelineSteps: (fixtures.timeline ?? []).length,
        narrativeTimelineSteps: narrativeTimelineSteps().length,
        narrativeFixtures: narrativeFixtures ? narrativeFixtureFile : null,
        narrativeSessionId: narrativeFixtures?.sessionId ?? null,
        engines: enginesFor().map((engine) => engine.id),
        capabilities: currentCapabilities(),
        autoplay: args.autoplay,
        autoplayNarrative: args.autoplayNarrative,
        playing: state.scriptPlaying,
        archived: [...state.archived],
        rpc: state.rpc,
        connects: state.connects,
        hellos: state.hellos,
        drops: state.drops,
        stashPulls: state.stashPulls,
        stashAcks: state.stashAcks,
        uptimeMs: Date.now() - state.createdAt,
      })
      return
    }

    // A loopback stash relay. The phone's relay base URL carries `/r/<room>`, so
    // both routes match on the suffix after that room segment.
    if (request.method === 'GET' && url.pathname.endsWith('/stash/v1/pull')) {
      state.stashPulls += 1
      log(`stash.pull ${url.pathname}`)
      json(response, 200, { bundles: state.stash.bundles })
      return
    }
    if (request.method === 'POST' && url.pathname.endsWith('/stash/v1/ack')) {
      const body = await readBody(request)
      const ids = new Set(Array.isArray(body.bundleIds) ? body.bundleIds : [])
      state.stash.bundles = state.stash.bundles.filter((bundle) => !ids.has(bundle.bundleId))
      state.stashAcks += 1
      log(`stash.ack ${url.pathname} (${ids.size} id(s))`)
      json(response, 200, { ok: true })
      return
    }

    // Control endpoints. JSON over POST, answer JSON; scripts drive these with curl.
    if (request.method === 'POST' && url.pathname === '/ctl/push') {
      pushStep(await readBody(request))
      json(response, 200, { ok: true })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/play') {
      const body = await readBody(request)
      let steps
      if (Array.isArray(body.steps)) {
        steps = body.steps
      } else if (typeof body.timeline === 'string') {
        steps = timelineStepsFor(body.timeline)
        if (!steps) {
          json(response, 400, { error: 'unknown timeline', timeline: body.timeline })
          return
        }
      } else if (body.narrative === true) {
        steps = narrativeTimelineSteps()
      } else {
        steps = []
      }
      playSteps(steps)
      json(response, 200, { ok: true, steps: steps.length })
      return
    }
    if (request.method === 'GET' && url.pathname === '/ctl/engines') {
      json(response, 200, {
        engines: enginesFor(),
        capabilities: currentCapabilities(),
      })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/engines') {
      const body = await readBody(request)
      if (Array.isArray(body.engines)) {
        engineCatalog.current = structuredClone(body.engines)
      }
      const updates =
        body.availability && typeof body.availability === 'object'
          ? body.availability
          : body.id
            ? {
                [body.id]: {
                  ...(body.connected !== undefined ? { connected: Boolean(body.connected) } : {}),
                  ...(body.detail !== undefined ? { detail: body.detail } : {}),
                },
              }
            : null
      if (updates) {
        for (const [id, value] of Object.entries(updates)) {
          const index = engineCatalog.current.findIndex((engine) => engine.id === id)
          if (index < 0) continue
          if (typeof value === 'boolean') {
            const next = { ...engineCatalog.current[index], connected: value }
            if (value) delete next.detail
            engineCatalog.current[index] = next
          } else if (value && typeof value === 'object') {
            const next = { ...engineCatalog.current[index], ...value }
            if (value.connected === true && !('detail' in value)) delete next.detail
            engineCatalog.current[index] = next
          }
        }
      }
      json(response, 200, { ok: true, engines: enginesFor(), capabilities: currentCapabilities() })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/pending') {
      pushStep({ type: 'pending', pending: await readBody(request) })
      json(response, 200, { ok: true })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/event') {
      const body = await readBody(request)
      pushStep({ type: 'event', name: body.name, data: body.data ?? {} })
      json(response, 200, { ok: true })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/drop') {
      const dropped = clients.size
      for (const connection of [...clients]) {
        connection.open = false
        clients.delete(connection)
        connection.socket.destroy()
      }
      state.drops += 1
      log(`control: dropped ${dropped} client(s)`)
      json(response, 200, { ok: true, dropped })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/stash') {
      const body = await readBody(request)
      state.stash.bundles = structuredClone(Array.isArray(body.bundles) ? body.bundles : [])
      json(response, 200, { ok: true, bundles: state.stash.bundles.length })
      return
    }
    if (request.method === 'POST' && url.pathname === '/ctl/reset') {
      stopTimeline()
      state.pending = structuredClone(fixtures.pending ?? { approvals: [], questions: [] })
      state.messages = structuredClone(fixtures.messages)
      state.narratives = initialNarratives()
      state.archived.clear()
      state.uploads.clear()
      state.stash = { bundles: [] }
      engineCatalog.current = structuredClone(engineCatalog.defaults)
      state.autoplayed = false
      json(response, 200, { ok: true })
      return
    }
    json(response, 404, { error: 'not found', path: url.pathname })
  } catch (error) {
    json(response, 500, { error: String(error?.message ?? error) })
  }
})

server.on('upgrade', (request, socket, head) => {
  if ((request.url ?? '').split('?')[0] !== WS_PATH) {
    socket.destroy()
    return
  }
  const connection = acceptWebSocket(request, socket, head)
  if (!connection) return
  clients.add(connection)
  state.connects += 1
  log(`client ${connection.id.slice(0, 8)} connected (${clients.size} total)`)
  // The real host greets a socket with its welcome as soon as it is accepted; the
  // phone reads before it writes, so an immediate welcome is the supported order.
  sendText(connection, welcome())
  if (args.autoplay) playTimeline({ onlyOnce: true })
})

// ── selftest: verify the wire without a phone ────────────────────────────────
//
// `--selftest` starts the host on an ephemeral port, speaks to it the way the app
// does (HTTP hello, pair, WS handshake, one method call, one pushed state frame)
// and exits non-zero on the first disagreement. It exists because everything that
// could be wrong here -- the handshake accept key, a masked client frame, a state
// envelope whose byte layout drifted, a fixture the app could not parse -- would
// otherwise be discovered only on a booted emulator, minutes later.

if (args.selftest) {
  try {
    await runSelftest()
  } catch (error) {
    console.error('mock-host selftest: FAIL —', error?.message ?? error)
    // A listening server keeps Node alive even with a failing exitCode; leave now
    // so CI/scripts get the non-zero exit instead of a hung process.
    process.exit(1)
  }
}

async function runSelftest() {
  const { connect } = await import('node:net')
  const port = await new Promise((resolve) => {
    server.listen(0, '127.0.0.1', () => resolve(server.address().port))
  })
  const base = `http://127.0.0.1:${port}`
  const expect = (condition, message) => {
    if (!condition) throw new Error(message)
  }
  const EXPECTED_ENGINE_IDS = ['dsh', 'claude', 'codex', 'opencode', 'grok', 'antigravity']
  const postJson = async (path, body) => {
    const response = await fetch(`${base}${path}`, {
      method: 'POST',
      headers: { 'content-type': 'application/json' },
      body: JSON.stringify(body),
    })
    expect(response.ok, `${path} answered ${response.status}`)
    return response.json()
  }

  // 1. Identity and the six-engine catalog, the unauthenticated route pairing reads first.
  const hello = await (await fetch(`${base}${HELLO_PATH}`)).json()
  expect(hello.hostId === fixtures.host.hostId, `hello hostId was ${hello.hostId}`)
  expect(hello.protocolVersion === PROTOCOL_VERSION, 'hello protocolVersion')
  expect(
    Array.isArray(hello.engines) && hello.engines.length === 6,
    `hello must advertise six engines, got ${hello.engines?.length}`,
  )
  expect(
    EXPECTED_ENGINE_IDS.every((id) => hello.engines.some((engine) => engine.id === id)),
    'hello engines must include dsh/claude/codex/opencode/grok/antigravity',
  )
  const sampledEngine = hello.engines.find((engine) => engine.connected) ?? hello.engines[0]
  const perRequestOffline = await (await fetch(`${base}${HELLO_PATH}?offline=${sampledEngine.id}`)).json()
  const offlineEngine = perRequestOffline.engines?.find((engine) => engine.id === sampledEngine.id)
  expect(offlineEngine?.connected === false, 'per-request offline query must mark the engine unavailable')
  const unchangedEngine = hello.engines.find((engine) => engine.id === sampledEngine.id)
  expect(
    unchangedEngine?.connected === sampledEngine.connected,
    'per-request offline query must not mutate the catalog',
  )

  // 2. Pairing: the good code, then the refused one.
  const pair = await postJson(PAIR_PATH, {
    code: fixtures.pairing.code,
    protocolVersion: PROTOCOL_VERSION,
  })
  expect(pair.deviceToken === fixtures.pairing.deviceToken, 'pair deviceToken')
  const refused = await fetch(`${base}${PAIR_PATH}`, {
    method: 'POST',
    headers: { 'content-type': 'application/json' },
    body: JSON.stringify({ code: 'WRONG-CODE' }),
  })
  expect(refused.status === 401, `a wrong code answered ${refused.status}`)

  // 3. The WebSocket: handshake, welcome, methods, narrative events, a binary state push.
  const socket = connect(port, '127.0.0.1')
  await new Promise((resolve, reject) => {
    socket.once('connect', resolve)
    socket.once('error', reject)
  })
  const pending = []
  let buffer = Buffer.alloc(0)
  let upgraded = false
  const waiters = []
  socket.on('data', (chunk) => {
    buffer = Buffer.concat([buffer, chunk])
    if (!upgraded) {
      // The 101 response and the first frames share a socket; the headers are not
      // a WebSocket frame, so they are dropped before parsing starts.
      const end = buffer.indexOf('\r\n\r\n')
      if (end < 0) return
      const head = buffer.subarray(0, end + 4).toString('utf8')
      if (!head.startsWith('HTTP/1.1 101')) expect(false, `the upgrade answered ${head.split('\r\n')[0]}`)
      buffer = buffer.subarray(end + 4)
      upgraded = true
    }
    for (;;) {
      const parsed = readServerFrame(buffer)
      if (!parsed) break
      buffer = buffer.subarray(parsed.consumed)
      const waiter = waiters.shift()
      if (waiter) waiter(parsed)
      else pending.push(parsed)
    }
  })
  const nextFrame = (timeoutMs = 3000) =>
    new Promise((resolve, reject) => {
      if (pending.length) {
        resolve(pending.shift())
        return
      }
      const timer = setTimeout(() => reject(new Error('no frame within the timeout')), timeoutMs)
      waiters.push((frame) => {
        clearTimeout(timer)
        resolve(frame)
      })
    })
  const key = Buffer.from('mock-selftest-key-0123').toString('base64')
  socket.write(
    `GET ${WS_PATH} HTTP/1.1\r\nHost: 127.0.0.1:${port}\r\nUpgrade: websocket\r\n` +
      `Connection: Upgrade\r\nSec-WebSocket-Key: ${key}\r\nSec-WebSocket-Version: 13\r\n\r\n`,
  )
  const welcomeFrame = await nextFrame()
  expect(welcomeFrame.opcode === 0x1, 'the first socket frame must be a text welcome')
  expect(JSON.parse(welcomeFrame.payload.toString('utf8')).type === 'welcome', 'welcome frame type')

  socket.write(maskedClientFrame(0x1, Buffer.from(JSON.stringify({ v: 1, type: 'hello', token: pair.deviceToken }), 'utf8')))
  const secondWelcome = await nextFrame()
  expect(JSON.parse(secondWelcome.payload.toString('utf8')).type === 'welcome', 'the hello must be answered')

  let nextRequestId = 0
  const call = async (type, payload = {}) => {
    const id = `selftest-${++nextRequestId}`
    socket.write(
      maskedClientFrame(
        0x1,
        Buffer.from(JSON.stringify({ v: 1, type, id, payload }), 'utf8'),
      ),
    )
    const frame = await nextFrame()
    expect(frame.opcode === 0x1, `${type} reply must be a text frame`)
    const raw = frame.payload.toString('utf8')
    const parsed = JSON.parse(raw)
    expect(parsed.type === 'ok' && parsed.id === id, `${type} must answer ok (got ${parsed.type}/${parsed.id})`)
    return { raw, result: parsed.result }
  }
  const nextEvent = async (name) => {
    const frame = await nextFrame()
    expect(frame.opcode === 0x1, `${name} push must be a text frame`)
    const raw = frame.payload.toString('utf8')
    const parsed = JSON.parse(raw)
    expect(parsed.type === 'event' && parsed.event === name, `expected ${name} event, got ${parsed.event ?? parsed.type}`)
    return { raw, data: parsed.data }
  }

  const hostInfo = await call('host.info')
  const capabilities = hostInfo.result?.plugin?.capabilities ?? []
  expect(capabilities.includes('narrative.v1'), 'host.info.plugin.capabilities must include narrative.v1')
  expect(capabilities.includes('delegation.portal.v1'), 'host.info.plugin.capabilities must include delegation.portal.v1')
  const infoEngines = hostInfo.result?.engines ?? []
  expect(infoEngines.length === 6, `host.info.engines must return six engines, got ${infoEngines.length}`)
  expect(
    EXPECTED_ENGINE_IDS.every((id) => infoEngines.some((engine) => engine.id === id)),
    'host.info.engines must include all six engine ids',
  )
  // Control-plane availability toggle, then restore.
  const toggled = await postJson('/ctl/engines', { availability: { codex: { connected: false, detail: 'not running' } } })
  expect(
    toggled.engines.find((engine) => engine.id === 'codex')?.connected === false,
    '/ctl/engines must be able to mark an engine offline',
  )
  const restored = await postJson('/ctl/engines', { availability: { codex: true } })
  expect(
    restored.engines.find((engine) => engine.id === 'codex')?.connected === true,
    '/ctl/engines must be able to bring an engine back',
  )

  const list = await call('session.list')
  expect(
    Array.isArray(list.result?.items) && list.result.items.length === allSessions().length,
    `session.list item count (got ${list.result?.items?.length}, expected ${allSessions().length})`,
  )
  expect(
    narrativeFixtures && list.result.items.some((row) => row.sessionId === narrativeFixtures.sessionId),
    'session.list must include the narrative fixture session',
  )
  expect(
    list.result.items.some((row) => row.sessionId.includes(':')),
    'session.list must include engine-prefixed sessions',
  )

  // 4. narrative.v1 fixtures: snapshot, 64-bit seq, messages.narratives, background tasks, goal plan.
  expect(narrativeFixtures, 'narrative-fixtures.json must exist for the default selftest')
  const narrativeSessionId = narrativeFixtures.sessionId
  const narrativeSnapshot = await call('session.narrative', { sessionId: narrativeSessionId })
  expect(narrativeSnapshot.result?.sessionId === narrativeSessionId, 'session.narrative sessionId')
  expect(narrativeSnapshot.result?.segments?.length >= 1, 'session.narrative segments must be populated')
  expect(
    narrativeSnapshot.raw.includes('"anchorSeq":1798025100803000001'),
    'session.narrative must emit the 64-bit anchorSeq as an exact JSON number literal',
  )
  const flattenItems = (items) => (items ?? []).flatMap((item) => [item, ...flattenItems(item.children)])
  const narratedItems = narrativeSnapshot.result.segments.flatMap((segment) => flattenItems(segment.items))
  expect(
    narratedItems.some((item) => item.kind === 'group' && (item.children?.length ?? 0) > 0),
    'narrative fixture must include a group with children',
  )
  expect(narratedItems.some((item) => item.status === 'failed'), 'narrative fixture must include a failed item')
  expect(narratedItems.some((item) => item.status === 'rejected'), 'narrative fixture must include a rejected item')

  const messages = await call('session.messages', { sessionId: narrativeSessionId })
  expect(messages.result?.sessionId === narrativeSessionId, 'session.messages sessionId')
  expect(
    Array.isArray(messages.result?.narratives) && messages.result.narratives.length >= 1,
    'session.messages must attach narratives[]',
  )
  expect(
    messages.raw.includes('"seq":1798025100803000001'),
    'session.messages must emit the 64-bit seq as an exact JSON number literal',
  )
  expect(
    !/"seq":\s*1\.798025100803e\+18/i.test(messages.raw),
    'session.messages must not emit the 64-bit seq in scientific notation',
  )

  const backgrounds = await call('session.backgroundTasks', { sessionId: narrativeSessionId })
  expect(
    backgrounds.result?.sessionId === narrativeSessionId && backgrounds.result?.tasks?.length >= 1,
    'session.backgroundTasks must return the fixture task census',
  )
  const goalPlan = await call('session.goalPlan', { sessionId: narrativeSessionId })
  expect(
    goalPlan.result?.goal?.objective && goalPlan.result?.plan?.steps?.length >= 1,
    'session.goalPlan must return the fixture goal and plan',
  )
  if (narrativeFixtures.delegated) {
    const childSnapshot = await call('session.narrative', { sessionId: narrativeFixtures.delegated.sessionId })
    expect(
      childSnapshot.result?.provenance?.delegationId,
      'delegated session.narrative must include provenance',
    )
    expect(
      childSnapshot.result?.activeAnswer?.text,
      'delegated snapshot activeAnswer must decode using the desktop text field',
    )
  }

  // 5. Pushing narrative.update / narrative.answer over /ctl/push and /ctl/play.
  const selftestSessionId = 'dsh:mock-selftest-1'
  await postJson('/ctl/push', {
    type: 'narrative',
    sessionId: selftestSessionId,
    revision: 42,
    segment: {
      segmentId: 'selftest-seg-1',
      turn: 1,
      phase: 'running',
      focus: '正在验证叙事推送',
      startedAt: 1766304000000,
      thinking: { active: true, startedAt: 1766304000000, elapsedMs: null },
      items: [],
    },
  })
  const update = await nextEvent('narrative.update')
  expect(update.data?.sessionId === selftestSessionId, 'narrative.update sessionId')
  expect(update.data?.revision === 42, 'narrative.update revision')
  expect(update.data?.segment?.segmentId === 'selftest-seg-1', 'narrative.update segmentId')

  await postJson('/ctl/play', {
    steps: [
      {
        afterMs: 0,
        type: 'narrative-answer',
        sessionId: selftestSessionId,
        segmentId: 'selftest-seg-1',
        turn: 1,
        delta: 'Hello ',
        full: false,
        final: false,
      },
    ],
  })
  const delta = await nextEvent('narrative.answer')
  expect(
    delta.data?.sessionId === selftestSessionId &&
      delta.data?.segmentId === 'selftest-seg-1' &&
      delta.data?.delta === 'Hello ' &&
      delta.data?.full === false &&
      delta.data?.final === false,
    'narrative.answer delta event fields',
  )

  await postJson('/ctl/push', {
    type: 'narrative-answer',
    sessionId: selftestSessionId,
    segmentId: 'selftest-seg-1',
    turn: 1,
    delta: 'Hello world',
    full: true,
    final: true,
  })
  const finalAnswer = await nextEvent('narrative.answer')
  expect(
    finalAnswer.data?.delta === 'Hello world' && finalAnswer.data?.full === true && finalAnswer.data?.final === true,
    'narrative.answer final event fields',
  )

  const liveSnapshot = await call('session.narrative', { sessionId: selftestSessionId })
  expect(
    liveSnapshot.result?.segments?.some((segment) => segment.segmentId === 'selftest-seg-1'),
    'session.narrative must reflect pushed narrative.update segments',
  )
  expect(
    liveSnapshot.result?.activeAnswer?.final === true &&
      liveSnapshot.result?.activeAnswer?.text === 'Hello world',
    'session.narrative must reflect accumulated narrative.answer text',
  )
  const liveMessages = await call('session.messages', { sessionId: selftestSessionId })
  expect(
    liveMessages.result?.narratives?.some((segment) => segment.segmentId === 'selftest-seg-1'),
    'session.messages.narratives must include pushed narrative segments',
  )

  // 6. The legacy binary state-frame timeline still works.
  await postJson('/ctl/push', frameSteps[0])
  const binary = await nextFrame()
  expect(binary.opcode === 0x2, 'a pushed state must be a binary frame')
  const decoded = decodeStateEnvelope(binary.payload)
  expect(decoded.sessionId === (frameSteps[0].sessionId ?? ''),
    `state envelope sessionId was ${decoded.sessionId}`)
  expect(decoded.state === STATES[frameSteps[0].state], 'state code')

  socket.destroy()
  // An upgraded socket is not tracked by `server.close`; the host's own clients must
  // be torn down or the close callback never runs (and Node reports an unsettled
  // top-level await instead of an exit code).
  for (const connection of clients) connection.socket.destroy()
  clients.clear()
  server.closeAllConnections?.()
  await new Promise((resolve) => server.close(resolve))
  console.log(
    `mock-host selftest: PASS — ${allSessions().length} sessions, ${frameSteps.length} legacy frame(s), ` +
      `${narrativeTimelineSteps().length} narrative step(s), ${enginesFor().length} engines, ` +
      `${currentCapabilities().length} capabilities`,
  )
}

/** A masked client frame, as a browser/OkHttp writes it. */
function maskedClientFrame(opcode, payload) {
  const mask = Buffer.from([0x12, 0x34, 0x56, 0x78])
  let header
  if (payload.length < 126) {
    header = Buffer.from([0x80 | opcode, 0x80 | payload.length])
  } else {
    header = Buffer.alloc(4)
    header[0] = 0x80 | opcode
    header[1] = 0x80 | 126
    header.writeUInt16BE(payload.length, 2)
  }
  const masked = Buffer.alloc(payload.length)
  for (let i = 0; i < payload.length; i += 1) masked[i] = payload[i] ^ mask[i % 4]
  return Buffer.concat([header, mask, masked])
}

/** Parse one unmasked server frame (the mock host never masks its own frames). */
function readServerFrame(buffer) {
  if (buffer.length < 2) return null
  const opcode = buffer[0] & 0x0f
  let length = buffer[1] & 0x7f
  let offset = 2
  if (length === 126) {
    if (buffer.length < 4) return null
    length = buffer.readUInt16BE(2)
    offset = 4
  } else if (length === 127) {
    if (buffer.length < 10) return null
    length = Number(buffer.readBigUInt64BE(2))
    offset = 10
  }
  if (buffer.length < offset + length) return null
  return { opcode, payload: buffer.subarray(offset, offset + length), consumed: offset + length }
}

/** Decode the one-byte-session-id state envelope, to prove the frame is what we meant. */
function decodeStateEnvelope(bytes) {
  const idLength = bytes[0]
  const sessionId = bytes.subarray(1, 1 + idLength).toString('utf8')
  const frame = bytes.subarray(1 + idLength)
  return {
    sessionId,
    state: frame[1],
    flags: frame[2],
    interval: frame.readUInt32BE(3),
    textSeq: frame.readUInt32BE(7),
    length: frame.readUInt16BE(11),
  }
}

// ── emit mode: the bytes the timeline would send, for the instrumentation test ─

if (args.emitFrames) {
  const frames = frameSteps.map((step, index) => {
    const sessionId = step.sessionId ?? fixtures.stream?.sessionId ?? fixtures.sessions?.[0]?.sessionId
    // Snapshot steps are resolved too, not just appends: the resolver is what keeps
    // each interval's text length, and an append after an untracked snapshot would
    // be emitted at textSeq 0 -- the exact drift the fixture test catches.
    const carries = step.flags?.includes('append') || step.flags?.includes('snapshot')
    const textSeq = carries ? resolveTextSeq(sessionId, step) : 0
    return {
      name: step.name ?? `step-${index + 1}`,
      sessionId,
      bytes: encodeStateEnvelope(sessionId, { ...step, textSeq }).toString('base64'),
    }
  })
  writeFileSync(args.emitFrames, `${JSON.stringify({ frames }, null, 2)}\n`)
  log(`wrote ${frames.length} frame(s) to ${args.emitFrames}`)
}

if (!args.selftest && !args.emitFrames) {
  server.listen(args.port, args.host, () => {
    log(`listening on http://${args.host}:${args.port}`)
    log(`  hello ${HELLO_PATH}   pair ${PAIR_PATH}   ws ${WS_PATH}`)
    log(`  pairing code: ${fixtures.pairing.code}  (fixtures: ${args.fixtures})`)
    log(`  emulator: mizar://pair?h=10.0.2.2:${args.port}&c=${fixtures.pairing.code}&n=Mock%20Studio&v=1`)
    log(`  timeline: ${(fixtures.timeline ?? []).length} step(s), autoplay=${args.autoplay}`)
    log(
      narrativeFixtures
        ? `  narrative: ${narrativeFixtureFile} (${narrativeTimelineSteps().length} step(s), session ${narrativeFixtures.sessionId ?? '-'}, ${enginesFor().length} engines)`
        : '  narrative: none (narrative-fixtures.json not found beside --fixtures)',
    )
  })
}
