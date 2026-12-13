#!/usr/bin/env python3
"""Generate the .drawio sources under docs/diagrams/.

Why a generator: a hand-edited mxCell drifts from the code it claims to describe. Every box,
edge and label on these figures is data below, so correcting a fact is one edit plus a re-run.

    python3 docs/diagrams/build_diagrams.py
    drawio --export --format png --scale 1.6 --border 12 \
        --output docs/diagrams/01-architecture.png docs/diagrams/01-architecture.drawio
    drawio --export --format svg --border 12 \
        --output docs/diagrams/01-architecture.svg docs/diagrams/01-architecture.drawio

Facts are sourced from the Java classes named in each subtitle. Change the code, change the
list, re-run — never paste a picture over a stale one.
"""
import html
import os

OUT = os.path.dirname(os.path.abspath(__file__))

# --- one style scale, one palette -------------------------------------------------------------
BOX = ("rounded=1;whiteSpace=wrap;html=1;fillColor=#ffffff;strokeColor=#0b2545;"
       "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;")
INGRESS = ("rounded=1;whiteSpace=wrap;html=1;fillColor=#e0f2fe;strokeColor=#0369a1;"
           "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;")
SERVICE = ("rounded=1;whiteSpace=wrap;html=1;fillColor=#eef2ff;strokeColor=#4338ca;"
           "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;")
STORE = ("rounded=0;whiteSpace=wrap;html=1;fillColor=#f8fafc;strokeColor=#475467;"
         "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;fontStyle=1;")
DECISION = ("rhombus;whiteSpace=wrap;html=1;fillColor=#fff7ed;strokeColor=#c2410c;"
            "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;")
OK = ("rounded=1;whiteSpace=wrap;html=1;fillColor=#dcfce7;strokeColor=#15803d;"
      "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;")
FAIL = ("rounded=1;whiteSpace=wrap;html=1;fillColor=#fee2e2;strokeColor=#b91c1c;"
        "strokeWidth=1.5;fontFamily=Helvetica;fontSize=11;")
EXTERNAL = ("rounded=1;whiteSpace=wrap;html=1;fillColor=#f2f4f7;strokeColor=#667085;"
            "strokeWidth=1.5;dashed=1;fontFamily=Helvetica;fontSize=11;")
NOTE = ("shape=note;whiteSpace=wrap;html=1;fillColor=#f8fafc;strokeColor=#94a3b8;"
        "strokeWidth=1;dashed=1;fontFamily=Helvetica;fontSize=10;align=left;spacingLeft=6;")
BAND = ("rounded=0;whiteSpace=wrap;html=1;fillColor=none;strokeColor=#94a3b8;"
        "strokeWidth=1;dashed=1;verticalAlign=top;fontFamily=Helvetica;fontSize=12;"
        "fontStyle=1;align=left;spacingLeft=8;")
TITLE = ("text;html=1;fontFamily=Helvetica;fontSize=18;fontStyle=1;align=left;"
         "verticalAlign=middle;fontColor=#101828;")
SUBTITLE = ("text;html=1;fontFamily=Helvetica;fontSize=12;align=left;verticalAlign=middle;"
            "fontColor=#475467;")
LEGEND = ("text;html=1;fontFamily=Helvetica;fontSize=10;align=left;verticalAlign=middle;"
          "fontColor=#475467;")
EDGE = ("edgeStyle=orthogonalEdgeStyle;rounded=1;html=1;strokeColor=#334155;strokeWidth=1;"
        "endArrow=block;fontFamily=Helvetica;fontSize=10;labelBackgroundColor=#ffffff;")
EDGE_BAD = ("edgeStyle=orthogonalEdgeStyle;rounded=1;html=1;strokeColor=#b91c1c;strokeWidth=1;"
            "dashed=1;endArrow=block;fontFamily=Helvetica;fontSize=10;"
            "labelBackgroundColor=#ffffff;")
EDGE_NOTE = ("edgeStyle=orthogonalEdgeStyle;rounded=1;html=1;strokeColor=#94a3b8;strokeWidth=1;"
             "dashed=1;endArrow=none;fontFamily=Helvetica;fontSize=10;")


class Graph:
    def __init__(self):
        self.cells = []
        self.n = 0
        self.max_x = 0
        self.max_y = 0
        self.geom = {}

    def v(self, value, x, y, w, h, style=BOX):
        self.n += 1
        cid = f"v{self.n}"
        self.cells.append(
            f'<mxCell id="{cid}" value="{html.escape(value)}" style="{style}" vertex="1" parent="1">'
            f'<mxGeometry x="{int(x)}" y="{int(y)}" width="{int(w)}" height="{int(h)}" as="geometry"/>'
            "</mxCell>")
        self.geom[cid] = (int(x), int(y), int(w), int(h))
        self.max_x = max(self.max_x, int(x + w))
        self.max_y = max(self.max_y, int(y + h))
        return cid

    def rail(self, src, label, width=270, offset=0, height=58):
        """A failure box vertically centred on the box or diamond that produces it.

        Centring on the source is what keeps a refused export readable: a fixed top-down
        stack drifts one step behind the decisions and its edges then appear to answer the
        wrong question.
        """
        sx, sy, sw, sh = self.geom[src]
        return self.v(label, sx + sw + 80, sy + (sh - height) // 2 + offset,
                      width, height, FAIL)

    def e(self, src, dst, label="", style=EDGE, exit_at=None, entry_at=None, points=None):
        self.n += 1
        lab = f' value="{html.escape(label)}"' if label else ' value=""'
        st = style
        if exit_at:
            st += f"exitX={exit_at[0]};exitY={exit_at[1]};exitDx=0;exitDy=0;"
        if entry_at:
            st += f"entryX={entry_at[0]};entryY={entry_at[1]};entryDx=0;entryDy=0;"
        geo = '<mxGeometry relative="1" as="geometry">'
        if points:
            geo += '<Array as="points">' + "".join(
                f'<mxPoint x="{int(px)}" y="{int(py)}"/>' for px, py in points) + "</Array>"
        geo += "</mxGeometry>"
        self.cells.append(
            f'<mxCell id="e{self.n}"{lab} style="{st}" edge="1" parent="1" '
            f'source="{src}" target="{dst}">{geo}</mxCell>')

    def write(self, path, name, width, height):
        xml = (
            '<mxfile host="app.diagrams.net" agent="Hermes" version="24.7.17" type="device">\n'
            f'  <diagram id="{name}" name="{name}">\n'
            '    <mxGraphModel dx="1400" dy="900" grid="1" gridSize="10" guides="1" '
            'tooltips="1" connect="1" arrows="1" fold="1" page="1" pageScale="1" '
            f'pageWidth="{int(width)}" pageHeight="{int(height)}" math="0" shadow="0">\n'
            "      <root>\n        <mxCell id=\"0\"/>\n        <mxCell id=\"1\" parent=\"0\"/>\n"
            "        " + "\n        ".join(self.cells) + "\n      </root>\n"
            "    </mxGraphModel>\n  </diagram>\n</mxfile>\n")
        with open(path, "w", encoding="utf-8") as handle:
            handle.write(xml)
        return path


def header(g, title, subtitle, width=1120):
    g.v(title, 24, 16, width - 48, 30, TITLE)
    g.v(subtitle, 24, 50, width - 48, 22, SUBTITLE)


def legend(g, y, items):
    g.v(items, 24, y, 900, 18, LEGEND)


# ---------------------------------------------------------------------------------------------
# 01 — runtime architecture
# ---------------------------------------------------------------------------------------------
def architecture():
    """Runtime tiers, left to right: request → services → stores; outbound in its own column.

    The outbound column is deliberately vertical: three transports hanging off one relay's right
    edge in a row makes the connector to the third box pass through the first two, which reads as
    a serial chain Slack → Teams → Email rather than three independent transports.
    """
    g = Graph()
    width = 1180
    header(g, "AEM Job Manager — runtime architecture",
           "Post-hardening shape. Sources: ApiResources, api.servlet/*, api.model/*, service/*, "
           "relay/ChatOpsRelayImpl, audit/AuditServiceImpl", width)

    browser = g.v("Browser — Granite page + React client library\n"
                  "/apps/aem-job-manager/content/dashboard.html", 24, 96, 736, 58, INGRESS)
    read = g.v("Read endpoints — Sling Models exporters\n"
               "meta · stats · audit · health · queue · diagnostics · explain", 24, 190, 356, 62, BOX)
    write = g.v("Write endpoints — resource-type servlets\naction · elevation · quarantine · "
                "scheduled · views · bulk", 404, 190, 356, 62, BOX)

    band_y, band_h = 276, 172
    g.v("SERVICE TIER  (OSGi DS components)", 24, band_y, 736, band_h, BAND)
    services = [
        ("RoleResolver + TopicPolicy\n+ ElevationService", 44, band_y + 32),
        ("JobQueryService\nread model · cursors", 292, band_y + 32),
        ("JobControlService\nJobActionPolicy · audit", 540, band_y + 32),
        ("BulkRecoveryService\nchunks · progress", 44, band_y + 98),
        ("AuditService\nappend · query · purge", 292, band_y + 98),
        ("QuarantineService\nReadinessService", 540, band_y + 98),
    ]
    svc = {label.split("\n")[0].split(" ")[0]: g.v(label, x, y, 228, 54, SERVICE)
           for label, x, y in services}

    store_y = 478
    g.v("REPOSITORY  (service users only)", 24, store_y, 736, 128, BAND)
    var_store = g.v("/var/aem-job-manager\naudit · requests · elevation\nquarantine · bulk",
                    44, store_y + 34, 232, 62, STORE)
    inst_store = g.v("/var/aem-job-manager\ninstances · metrics", 292, store_y + 34, 196, 62, STORE)
    conf_store = g.v("/conf/aem-job-manager\nownership · views", 504, store_y + 34, 236, 62, STORE)

    out_x, out_w = 800, 356
    g.v("OUTBOUND  (one pipeline, one log stream)", out_x, 190, out_w, 450, BAND)
    # The relay is a tall box on the left and the transports a column on the right: one edge that
    # travels down a stack of transports reads as a serial chain, which is the opposite of the
    # design (three independent transports, each attempted on its own).
    relay = g.v("ChatOpsRelay\nafterAction /\nafterOperation", out_x + 12, 236, 150, 196, SERVICE)
    slack = g.v("Slack\nrelaySlackWebhookUrl", out_x + 190, 240, 150, 48, BOX)
    teams = g.v("Teams\nrelayTeamsWebhookUrl", out_x + 190, 300, 150, 48, BOX)
    email = g.v("Email — DEFAULT\nrelayEmailRecipients", out_x + 190, 360, 150, 58, OK)
    mailer = g.v("Day CQ Mail Service\n(platform)", out_x + 190, 430, 150, 44, EXTERNAL)
    logger = g.v("LoggerAuditSink — NDJSON lines", out_x + 12, 500, 328, 54, SERVICE)
    forwarder = g.v("Log forwarder → Splunk · Sentinel\n(outside this repository)",
                    out_x + 12, 566, 328, 54, EXTERNAL)

    g.e(browser, read)
    g.e(browser, write)
    g.e(read, svc["JobQueryService"], "queries")
    g.e(write, svc["RoleResolver"], "authorizes")
    g.e(write, svc["JobControlService"], "executes")
    g.e(write, svc["BulkRecoveryService"], "starts")
    for src in (svc["RoleResolver"], svc["JobControlService"], svc["BulkRecoveryService"],
                svc["AuditService"], svc["QuarantineService"]):
        g.e(src, var_store, "", EDGE)
    g.e(svc["QuarantineService"], inst_store, "", EDGE)
    g.e(svc["JobQueryService"], inst_store, "", EDGE)
    g.e(svc["RoleResolver"], conf_store, "", EDGE)
    g.e(svc["JobControlService"], relay, "on applied write")
    g.e(relay, slack, "", EDGE, exit_at=(1.0, 0.14), entry_at=(0.0, 0.5))
    g.e(relay, teams, "", EDGE, exit_at=(1.0, 0.45), entry_at=(0.0, 0.5))
    g.e(relay, email, "", EDGE, exit_at=(1.0, 0.78), entry_at=(0.0, 0.5))
    g.e(email, mailer, "SMTP")
    g.e(svc["AuditService"], logger, "every record", EDGE,
        exit_at=(1.0, 0.5), entry_at=(0.0, 0.5))
    g.e(logger, forwarder)
    legend(g, 660,
           "Blue: request ingress   Indigo: OSGi service   Grey/bold: JCR store   "
           "Green: default channel   Dashed grey: platform or outside this bundle")
    g.write(os.path.join(OUT, "01-architecture.drawio"), "architecture", width, 704)


# ---------------------------------------------------------------------------------------------
# 02 — notification pipeline
# ---------------------------------------------------------------------------------------------
def notifications():
    g = Graph()
    width = 1180
    header(g, "Notification pipeline — one relay, email by default",
           "ChatOpsRelayImpl + JobManagerConfig. Slack and Teams are opt-in by URL; email is the "
           "default channel. Caps: 30 per hour, queue 100.", width)

    x, w = 330, 470
    rail_x, rail_w = 880, 270
    y = 100
    spine = []

    def step(label, style, h):
        nonlocal y
        cid = g.v(label, x, y, w, h, style)
        spine.append(cid)
        bottom = y + h
        y = bottom + 24
        return cid, bottom

    write, _ = step("Write applied and audited\n(the write never waits for a notification)", INGRESS, 56)
    build, _ = step("Build redacted summary\nJobMapper.redactText on every field; max 10 items", BOX, 56)
    enabled, _ = step("relayEnabled?", DECISION, 84)
    targets, _ = step("Any target configured?\nSlack URL · Teams URL · email recipients", DECISION, 90)
    cap, _ = step("Cap left this interval?\n30 per 3600 s, rolling", DECISION, 84)
    queued, _ = step("Bounded queue\n1 daemon thread, 100 slots", BOX, 52)
    accepted, _ = step("Accepted by the queue?", DECISION, 84)
    deliver, _ = step("Every configured transport, independently\n"
                      "Slack writes text · Teams writes an adaptive card", BOX, 58)
    audit, _ = step("Audit per transport\nRELAY_SENT / RELAY_FAILED — one failure never cancels another",
                    OK, 58)

    g.e(write, build)
    g.e(build, enabled)
    g.e(enabled, targets, "yes")
    g.e(targets, cap, "yes")
    g.e(cap, queued, "yes")
    g.e(queued, accepted)
    g.e(accepted, deliver, "yes")
    g.e(deliver, audit)

    # rail: one terminal per refusal, centred on the decision that produced it
    disabled = g.rail(enabled, "DISABLED\nnot audited: relay off is the shipped default")
    notcfg = g.rail(targets, "NOT_CONFIGURED\naudited — names email as the default channel")
    caphit = g.rail(cap, "CAP_REACHED\naudited — nothing queued")
    full = g.rail(accepted, "QUEUE_FULL\naudited — summary dropped")
    g.e(enabled, disabled, "no", EDGE_BAD, exit_at=(1.0, 0.5))
    g.e(targets, notcfg, "no", EDGE_BAD, exit_at=(1.0, 0.5))
    g.e(cap, caphit, "no", EDGE_BAD, exit_at=(1.0, 0.5))
    g.e(accepted, full, "no", EDGE_BAD, exit_at=(1.0, 0.5))

    g.v("Email is attempted whenever relayEmailRecipients is non-empty; it is the channel that "
        "needs no webhook. Slack and Teams are disabled individually by an empty URL, and a "
        "non-HTTPS URL is logged and ignored.", 24, y, 820, 44, NOTE)
    legend(g, y + 52, "Amber: decision   Green: successful outcome   Red: refused/dropped, each "
                      "with its own audit code")
    g.write(os.path.join(OUT, "02-notifications.drawio"), "notifications", width, y + 92)


# ---------------------------------------------------------------------------------------------
# 03 — the single authorization decision
# ---------------------------------------------------------------------------------------------
def authorization():
    g = Graph()
    width = 1180
    header(g, "Write authorization — one decision, four consumers",
           "JobActionPolicy.decide(...) is called by JobMapper (buttons), JobControlServiceImpl "
           "(the write), the console, and the explainer.", width)

    x, w = 330, 470
    rail_x, rail_w = 880, 270
    y = 100
    ids = []

    def step(label, style, h):
        nonlocal y
        cid = g.v(label, x, y, w, h, style)
        ids.append(cid)
        y += h + 22
        return cid

    request = step("Write request\nrole · action · job id", INGRESS, 50)
    caps = step("Capabilities present?", DECISION, 80)
    writable = step("Writable?\nreadOnlyMode off, or YOUR elevation is live", DECISION, 90)
    role = step("Role allows the action?\noperator for stop/retry/requeue, admin for remove", DECISION, 90)
    switch = step("Action enabled in config?\nallowStop · allowRetry · allowRequeue · allowRemove",
                  DECISION, 90)
    state = step("Job state readable?", DECISION, 80)
    topic = step("Topic inside the caller's scope?\nTopicPolicy prefixes", DECISION, 90)
    ootb = step("Out-of-the-box topic?\nallowOotbOperations", DECISION, 84)
    jobstate = step("The job's own state permits it?\nACTIVE/QUEUED · FAILED/STOPPED · terminal",
                    DECISION, 90)
    allow = step("ALLOW — execute, audit INTENT then outcome", OK, 52)

    g.e(request, caps)
    g.e(caps, writable, "yes")
    g.e(writable, role, "yes")
    g.e(role, switch, "yes")
    g.e(switch, state, "yes")
    g.e(state, topic, "readable")
    g.e(topic, ootb, "yes")
    g.e(ootb, jobstate, "allowed")
    g.e(jobstate, allow, "yes")

    ry = 128
    denies = [
        ("ROLE_TOO_LOW — no capabilities", caps),
        ("READ_ONLY — nobody may write", writable),
        ("ROLE_TOO_LOW — role below action", role),
        ("ACTION_DISABLED", switch),
        ("UNKNOWN_STATE — fail closed", state),
        ("TOPIC_NOT_PERMITTED — outside your teams", topic),
        ("OOTB_PROTECTED", ootb),
        ("STATE_NOT_STOPPABLE · TERMINAL ·\nRETRIES_EXHAUSTED · RERUN_NOT_ALLOWED", jobstate),
    ]
    for label, src in denies:
        box = g.rail(src, label)
        g.e(src, box, "no", EDGE_BAD, exit_at=(1.0, 0.5))

    g.v("Reason codes are stable strings: the API returns them, the console translates them, and "
        "no path infers intent from a message. Administrators have topicPrefixes = null, i.e. "
        "unrestricted.", 24, y, 820, 44, NOTE)
    legend(g, y + 52, "Amber: gate   Green: allowed   Red: the exact code the caller receives")
    g.write(os.path.join(OUT, "03-authorization.drawio"), "authorization", width, y + 92)


# ---------------------------------------------------------------------------------------------
# 04 — per-user break-glass elevation
# ---------------------------------------------------------------------------------------------
def elevation():
    g = Graph()
    width = 1180
    header(g, "Break-glass elevation — per user, time-boxed",
           "ElevationService + ElevationServiceImpl. Record path: "
           "/var/aem-job-manager/elevation/[sha256 of the user id].", width)

    x, w = 330, 470
    rail_x, rail_w = 880, 270
    y = 100
    ids = []

    def step(label, style, h):
        nonlocal y
        cid = g.v(label, x, y, w, h, style)
        ids.append(cid)
        y += h + 22
        return cid

    idle = step("No grant for this user\nwrites stay read-only FOR THEM", INGRESS, 54)
    post = step("POST /api/elevation\nrole admin · allowElevation on · write tier", BOX, 60)
    reason = step("Reason long enough? (minReasonLength when required)", DECISION, 80)
    ticket = step("Ticket matches elevationTicketPattern?\n(empty pattern = not enforced)",
                  DECISION, 90)
    record = step("Write the per-user record\nid · userId · reason · ticket · grantedAt · expiresAt\n"
                  "5–240 minutes, clamped by maxElevationMinutes", BOX, 72)
    active = step("active(userId) — this user's grant is live", OK, 54)
    uses = step("capabilitiesFor(userId): writable =\n!readOnlyMode OR active(userId) != null",
                SERVICE, 60)
    lapse = step("Expiry task / DELETE revoke\nclear properties, keep the node", BOX, 60)
    cleared = step("Record cleared — audit records the lapse or the early revoke", STORE, 54)

    g.e(idle, post)
    g.e(post, reason)
    g.e(reason, ticket, "yes")
    g.e(ticket, record, "yes")
    g.e(record, active)
    g.e(active, uses)
    g.e(uses, lapse)
    g.e(lapse, cleared)

    no_reason = g.rail(reason, "403 — reason required", width=250, height=52)
    bad_ticket = g.rail(ticket, "400 TICKET_INVALID", width=250, height=52)
    g.e(reason, no_reason, "no", EDGE_BAD, exit_at=(1.0, 0.5))
    g.e(ticket, bad_ticket, "no", EDGE_BAD, exit_at=(1.0, 0.5))

    g.v("A grant never applies to anyone else: alice's record leaves bob read-only. That is the "
        "whole point of the per-user node — the earlier single node elevated every operator the "
        "moment one admin enabled writes.", 24, y, 820, 56, NOTE)
    legend(g, y + 64, "Blue: start   Amber: guards   Green: live grant   Red: refused")
    g.write(os.path.join(OUT, "04-elevation.drawio"), "elevation", width, y + 104)


# ---------------------------------------------------------------------------------------------
# 05 — audit trail and retention
# ---------------------------------------------------------------------------------------------
def audit():
    g = Graph()
    width = 1180
    header(g, "Audit trail — append, forward, purge",
           "AuditServiceImpl + LoggerAuditSink + AuditRetentionTask. Chain, seals, holds and "
           "purge receipts were removed deliberately.", width)

    x, w = 330, 470
    y = 100
    ids = []

    def step(label, style, h):
        nonlocal y
        cid = g.v(label, x, y, w, h, style)
        ids.append(cid)
        y += h + 22
        return cid

    event = step("AuditEvent\naction · actor · role · job · outcome · metadata", INGRESS, 58)
    record = step("record(event)\nINTENT before the write, outcome after it", BOX, 56)
    append = step("Append one child node\n/var/aem-job-manager/audit/[yyyy]/[MM]/[dd]/[ts]-[uuid]",
                  STORE, 64)
    fanout = step("AuditSinkService fan-out\nafter the durable commit", BOX, 54)
    logger = step("LoggerAuditSink — NDJSON\none line per record, no request state", SERVICE, 58)
    forwarder = step("Platform log forwarder\n(Splunk · Datadog · Sentinel — outside this repo)",
                     EXTERNAL, 58)
    retention = step("AuditRetentionTask — nightly\npurge older than auditRetentionDays (90)",
                     SERVICE, 58)
    purge = step("retention subservice deletes expired day buckets\n(the audit writer cannot remove)",
                 STORE, 58)

    g.e(event, record)
    g.e(record, append)
    g.e(append, fanout)
    g.e(fanout, logger)
    g.e(logger, forwarder)
    g.e(retention, purge)

    g.v("Removed on purpose: prevHash/recordHash chaining, day-bucket seals, legal holds and purge "
        "receipts. JCR is not a WORM store — an admin with CRX/DE access can edit it — so the chain "
        "proved nothing an external SIEM does not. Rows written before the cut keep their old hash "
        "properties and are simply unread.", 24, y, 860, 64, NOTE)
    legend(g, y + 74, "Indigo: in-bundle   Grey: outside the repository   Bold: JCR store")
    g.write(os.path.join(OUT, "05-audit-retention.drawio"), "audit-retention", width, y + 114)


# ---------------------------------------------------------------------------------------------
# 06 — throttled bulk recovery
# ---------------------------------------------------------------------------------------------
def bulk():
    g = Graph()
    width = 1180
    header(g, "Bulk recovery — chunked, re-authorized, cancellable",
           "BulkRecoveryService. Chunks of maxBulkActions (25), pause 250 ms, cap "
           "bulkRecoveryMaxJobs (2000).", width)

    x, w = 330, 470
    rail_x, rail_w = 880, 270
    y = 100
    ids = []

    def step(label, style, h):
        nonlocal y
        cid = g.v(label, x, y, w, h, style)
        ids.append(cid)
        y += h + 22
        return cid

    post = step("POST /api/bulk\naction · jobIds · reason · requestId", INGRESS, 54)
    guard = step("Operator role · write tier · ids ≤ bulkRecoveryMaxJobs", DECISION, 80)
    claim = step("Write the progress record\n/var/aem-job-manager/bulk/[id] — QUEUED", STORE, 60)
    run = step("Single-thread runner takes the next chunk\n(25 ids, maxBulkActions)", SERVICE, 58)
    authz = step("JobControlService.execute\nJobActionPolicy re-checks every id —\n"
                 "a batch cannot exceed the caller's own scope", SERVICE, 72)
    accumulate = step("Accumulate applied / skipped / failed\nabandoned ids are never retried twice",
                      BOX, 58)
    cancel = step("Cancelled?", DECISION, 80)
    more = step("Jobs left?", DECISION, 76)
    done = step("DONE — finishedAt, counts, audit BULK_DONE", OK, 54)
    cancelled = step("CANCELLED — the running chunk finished, no new chunk started", FAIL, 56)

    g.e(post, guard)
    g.e(guard, claim, "yes")
    g.e(claim, run)
    g.e(run, authz)
    g.e(authz, accumulate)
    g.e(accumulate, cancel)
    g.e(cancel, more, "no")
    g.e(cancel, cancelled, "yes", EDGE_BAD, exit_at=(1.0, 0.5))
    g.e(more, run, "yes — next chunk", EDGE, exit_at=(0.0, 0.5), entry_at=(0.0, 0.5),
        points=[(260, y - 120), (260, 470)])
    g.e(more, done, "no")

    too_big = g.rail(guard, "400 BULK_TOO_LARGE", width=250, height=48, offset=-30)
    viewer = g.rail(guard, "403 — operator role required", width=250, height=48, offset=30)
    g.e(guard, too_big, "no", EDGE_BAD, exit_at=(1.0, 0.5))
    g.e(guard, viewer, "no", EDGE_BAD, exit_at=(1.0, 0.5))

    g.v("GET /api/bulk?id= reads the progress record (the console polls it); DELETE cancels. A pod "
        "recycle leaves a RUNNING record — this phase deliberately does not resume it.",
        24, y, 820, 44, NOTE)
    legend(g, y + 52, "Amber: guard/loop   Green: completed   Red: refused or cancelled")
    g.write(os.path.join(OUT, "06-bulk-recovery.drawio"), "bulk-recovery", width, y + 92)


def main():
    architecture()
    notifications()
    authorization()
    elevation()
    audit()
    bulk()
    print("wrote 6 diagram sources to", OUT)


if __name__ == "__main__":
    main()
