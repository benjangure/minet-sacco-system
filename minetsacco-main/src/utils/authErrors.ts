/**
 * Turns whatever a failed sign-in produced (a server message, a debug suffix, a raw JSON body,
 * a network error) into ONE short sentence a member or staff user can act on.
 * Technical detail never reaches the screen; it belongs in the server log.
 */

const BAD_CREDENTIALS = "Invalid username or password";
const GENERIC = "We could not sign you in. Please try again.";
const NETWORK = "Cannot reach the server. Check your internet connection and try again.";

const looksLikeJson = (s: string) => /^\s*[\[{]/.test(s);

function fromJson(raw: string): string {
  try {
    const parsed = JSON.parse(raw);
    const msg = parsed?.message ?? parsed?.error ?? parsed?.error_description;
    return typeof msg === "string" ? msg : "";
  } catch {
    return "";
  }
}

export function friendlyAuthError(input: unknown): string {
  let msg = "";
  if (typeof input === "string") msg = input;
  else if (input && typeof input === "object") {
    const e = input as any;
    msg = e.response?.data?.message || e.message || "";
    if (typeof msg !== "string") msg = "";
  }

  msg = msg.trim();
  if (!msg) return GENERIC;

  // A whole JSON body (or JSON glued into the message): pull the message out, or fall back to the generic one
  if (looksLikeJson(msg)) msg = fromJson(msg);
  // Debug / diagnostic suffixes such as "[HR debug: ...]" are for the server log, never for the screen
  msg = msg.replace(/\s*\[[^\]]*debug[^\]]*\]?.*$/i, "").trim();
  msg = msg.replace(/\s*\{[\s\S]*$/, "").trim(); // anything from the first "{" on is raw data
  if (!msg) return GENERIC;

  const lower = msg.toLowerCase();
  if (
    lower.includes("username or password") ||
    lower.includes("bad credentials") ||
    lower.includes("invalid credentials") ||
    lower.includes("incorrect password") ||
    lower.includes("401")
  ) {
    return BAD_CREDENTIALS;
  }
  if (
    lower.includes("failed to fetch") ||
    lower.includes("network error") ||
    lower.includes("networkerror") ||
    lower.includes("timeout") ||
    lower.includes("cannot connect") ||
    lower.includes("load failed")
  ) {
    return NETWORK;
  }
  // Server-side clean messages we do want people to read (locked account, wrong portal, service busy)
  if (msg.length > 200) return GENERIC;
  return msg;
}
