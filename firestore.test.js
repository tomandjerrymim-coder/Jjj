const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_uid_001";
const BOB_UID = "bob_uid_002";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function validScanPayload(userId, overrides = {}) {
  const ts = new Date(Date.now() - 2000);
  return {
    userId,
    title: "Login SQL Query Audit",
    language: "Kotlin",
    scanMode: "FULL_AUDIT",
    codeSnippet: "fun findUser(name: String) = db.rawQuery(\"SELECT * FROM users WHERE name = '\" + name + \"'\", null)",
    score: 38,
    grade: "F",
    summary: "Detected unsanitized SQL string concatenation creating injection risk.",
    remediatedCode: "fun findUser(name: String) = db.rawQuery(\"SELECT * FROM users WHERE name = ?\", arrayOf(name))",
    findings: [
      {
        title: "SQL Injection Risk",
        severity: "CRITICAL",
        cweId: "CWE-89",
        owaspCategory: "A03:2021 Injection",
        lineRange: "Line 1",
        description: "User input is concatenated directly into a raw SQL query.",
        impact: "Untrusted input may alter query logic or expose unauthorized records.",
        vulnerableSnippet: "db.rawQuery(\"SELECT * FROM users WHERE name = '\" + name + \"'\", null)",
        remediation: "Use parameterized queries with bound placeholders.",
        fixedSnippet: "db.rawQuery(\"SELECT * FROM users WHERE name = ?\", arrayOf(name))",
      },
    ],
    criticalCount: 1,
    highCount: 0,
    mediumCount: 0,
    lowCount: 0,
    status: "OPEN",
    notes: "",
    createdAt: ts,
    updatedAt: ts,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read, list, create, update, or delete scans", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/scans`).get());
  await assertFails(unauthDb.collection(`users/${ALICE_UID}/scans`).doc("scan_1").get());
  await assertFails(
    unauthDb.collection(`users/${ALICE_UID}/scans`).doc("scan_1").set(validScanPayload(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection(`users/${ALICE_UID}/scans`).doc("scan_1").delete()
  );
});

test("Authenticated owner can create, list, read, partially update, and delete valid scans", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ref = aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_alpha");

  await assertSucceeds(ref.set(validScanPayload(ALICE_UID)));
  await assertSucceeds(ref.get());
  await assertSucceeds(aliceDb.collection(`users/${ALICE_UID}/scans`).get());
  await assertSucceeds(
    aliceDb.collection(`users/${ALICE_UID}/scans`).orderBy("createdAt", "desc").get()
  );

  // Partial update mirroring ScanRepository.updateScanMeta
  await assertSucceeds(
    ref.update({
      title: "Patched Login Query Audit",
      status: "RESOLVED",
      notes: "Switched to bound query parameters.",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  await assertSucceeds(ref.delete());
});

test("Cross-user access is strictly denied", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    await ctx.firestore().collection(`users/${BOB_UID}/scans`).doc("bob_scan").set(validScanPayload(BOB_UID));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection(`users/${BOB_UID}/scans`).doc("bob_scan").get());
  await assertFails(aliceDb.collection(`users/${BOB_UID}/scans`).get());
  await assertFails(aliceDb.collection(`users/${BOB_UID}/scans`).doc("bob_scan").update({
    status: "RESOLVED",
    updatedAt: new Date(Date.now() - 500),
  }));
  await assertFails(aliceDb.collection(`users/${BOB_UID}/scans`).doc("bob_scan").delete());
  await assertFails(aliceDb.collection(`users/${ALICE_UID}/scans`).doc("spoof_scan").set(validScanPayload(BOB_UID)));
});

test("Rejects shadow fields, @DocumentId id key, future timestamps, and immutable field mutation", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ref = aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_guard");
  await assertSucceeds(ref.set(validScanPayload(ALICE_UID)));

  // Extra ghost field rejected
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_ghost").set(
      validScanPayload(ALICE_UID, { isAdmin: true })
    )
  );

  // Writing @DocumentId 'id' field rejected
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_with_id").set(
      validScanPayload(ALICE_UID, { id: "scan_with_id" })
    )
  );

  // Future timestamp rejected
  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_future").set(
      validScanPayload(ALICE_UID, { createdAt: new Date(Date.now() + 60000) })
    )
  );

  // Mutating immutable createdAt rejected
  await assertFails(
    ref.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Mutating non-allowlisted code field via update rejected
  await assertFails(
    ref.update({
      score: 100,
      updatedAt: new Date(Date.now() - 100),
    })
  );
});

test("Rejects invalid enums, out-of-range score, and oversized strings", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_bad_mode").set(
      validScanPayload(ALICE_UID, { scanMode: "EXPLOIT_MODE" })
    )
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_bad_score").set(
      validScanPayload(ALICE_UID, { score: 150 })
    )
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_long_title").set(
      validScanPayload(ALICE_UID, { title: "A".repeat(121) })
    )
  );

  await assertFails(
    aliceDb.collection(`users/${ALICE_UID}/scans`).doc("scan_bad_status").set(
      validScanPayload(ALICE_UID, { status: "DELETED" })
    )
  );
});
