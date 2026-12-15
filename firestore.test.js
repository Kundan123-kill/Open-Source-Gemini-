const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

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

test("Unauthenticated user cannot read or write any Nexa data", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("conversations").get()
  );
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .set({
        userId: ALICE_UID,
        title: "Hack",
        pinned: false,
        modelTier: "FAST",
        messageCount: 0,
        lastMessagePreview: "",
        createdAt: new Date(Date.now() - 1000),
        updatedAt: new Date(Date.now() - 1000),
      })
  );
});

test("Owner can create, list, update, and delete conversations and messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .set({
        userId: ALICE_UID,
        title: "First chat",
        pinned: false,
        modelTier: "FAST",
        messageCount: 1,
        lastMessagePreview: "Hello Nexa",
        createdAt: now,
        updatedAt: now,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .orderBy("updatedAt", "desc")
      .get()
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .update({
        title: "Pinned chat",
        pinned: true,
        updatedAt: new Date(Date.now() - 1000),
      })
  );

  // Reject ghost field injection
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .update({
        isAdmin: true,
        updatedAt: new Date(Date.now() - 500),
      })
  );

  // Create message without @DocumentId id key
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .collection("messages")
      .doc("msg_1")
      .set({
        userId: ALICE_UID,
        role: "model",
        content: "Hello! How can I help?",
        modelUsed: "gemini-4-hydrogen",
        attachmentNames: [],
        attachmentPaths: [],
        feedback: "NONE",
        followUps: ["Explain more", "Give an example"],
        createdAt: now,
        updatedAt: now,
      })
  );

  // Update feedback on message
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .collection("messages")
      .doc("msg_1")
      .update({
        feedback: "LIKE",
        updatedAt: new Date(Date.now() - 500),
      })
  );

  // Reject adding id field on create
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("conversations")
      .doc("conv_1")
      .collection("messages")
      .doc("msg_bad")
      .set({
        id: "msg_bad",
        userId: ALICE_UID,
        role: "user",
        content: "Bad",
        modelUsed: "FAST",
        attachmentNames: [],
        attachmentPaths: [],
        feedback: "NONE",
        followUps: [],
        createdAt: now,
        updatedAt: now,
      })
  );
});

test("Cross-user access is strictly denied across all subcollections", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    const now = new Date(Date.now() - 5000);
    await db.collection("users").doc(BOB_UID).set({
      userId: BOB_UID,
      displayName: "Bob",
      email: "bob@example.com",
      createdAt: now,
      updatedAt: now,
    });
    await db
      .collection("users")
      .doc(BOB_UID)
      .collection("assistants")
      .doc("ast_1")
      .set({
        userId: BOB_UID,
        name: "Code Coach",
        iconKey: "code",
        instructions: "Help with Kotlin",
        fileNames: [],
        knowledgeText: "",
        createdAt: now,
        updatedAt: now,
      });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  await assertFails(aliceDb.collection("users").doc(BOB_UID).get());
  await assertFails(
    aliceDb.collection("users").doc(BOB_UID).collection("assistants").get()
  );
  await assertFails(
    aliceDb
      .collection("users")
      .doc(BOB_UID)
      .collection("memories")
      .doc("mem_1")
      .set({
        userId: ALICE_UID,
        content: "Injected",
        category: "pref",
        createdAt: new Date(Date.now() - 1000),
        updatedAt: new Date(Date.now() - 1000),
      })
  );
});

test("Owner can manage assistants, memories, settings, usage, and generatedImages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 2000);

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("settings")
      .doc("preferences")
      .set({
        userId: ALICE_UID,
        themeMode: "DARK",
        defaultModel: "THINKING",
        voiceSpeed: 1.0,
        language: "English",
        responseStyle: "BALANCED",
        memoryEnabled: true,
        chatHistoryEnabled: true,
        createdAt: now,
        updatedAt: now,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("usage")
      .doc("2026-12-15")
      .set({
        userId: ALICE_UID,
        dateKey: "2026-12-15",
        messageCount: 3,
        imageCount: 1,
        liveSeconds: 45,
        createdAt: now,
        updatedAt: now,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("assistants")
      .doc("ast_1")
      .set({
        userId: ALICE_UID,
        name: "Study Buddy",
        iconKey: "school",
        instructions: "Quiz me gently.",
        fileNames: ["notes.txt"],
        knowledgeText: "Kotlin coroutines notes",
        createdAt: now,
        updatedAt: now,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("memories")
      .doc("mem_1")
      .set({
        userId: ALICE_UID,
        content: "Prefers concise bullet points",
        category: "Style",
        createdAt: now,
        updatedAt: now,
      })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("generatedImages")
      .doc("img_1")
      .set({
        userId: ALICE_UID,
        prompt: "Minimalist studio desk",
        aspectRatio: "1:1",
        localPath: "/data/user/0/app/files/img_1.png",
        createdAt: now,
        updatedAt: now,
      })
  );
});
