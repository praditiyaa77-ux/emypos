import test from "node:test";
import assert from "node:assert/strict";

test("EmyPOS package metadata is present", async () => {
  const pkg = await import("../package.json", { with: { type: "json" } });
  assert.equal(pkg.default.name, "emypos");
  assert.ok(pkg.default.scripts.build);
});
