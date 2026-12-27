// Makes a setup code, which lets the first phone in. It works once.
//   node new-code.mjs | npx wrangler secret put SETUP_HASH
// The code goes to setup-code.txt and the screen. Only its fingerprint (SHA-256) is passed on to Cloudflare.
import { createHash, randomBytes } from "node:crypto";
import { writeFileSync } from "node:fs";

const LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"; // without I, O, 0 and 1
const code = Array.from(randomBytes(12), b => LETTERS[b % 32]).join("");
const shown = code.match(/.{4}/g).join("-");
writeFileSync(new URL("setup-code.txt", import.meta.url), shown + "\n");
console.error(`Your setup code is ${shown}. It is also in setup-code.txt.`);
process.stdout.write(createHash("sha256").update(code).digest("hex"));
