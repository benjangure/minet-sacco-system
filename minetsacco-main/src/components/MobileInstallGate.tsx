/**
 * On a phone's web browser the site shows ONE thing: install the app.
 * No login form, no banner, no marketing detail. People who cannot or do not want to install
 * (for example iPhone users, or someone on a borrowed phone) can still "Continue in browser".
 *
 * Only the public entry pages are covered. Deep links such as password-reset emails, and anyone who is
 * already signed in, go straight through. The native app and an installed home-screen app never see this.
 */

import { ReactNode, useEffect, useState } from "react";
import { useLocation } from "react-router-dom";
import { Capacitor } from "@capacitor/core";
import { Download, Share, PlusSquare, Copy, Check } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useAuth } from "@/contexts/AuthContext";
import logo from "@/assets/images/logo.png";

const APK_URL = "/minet-sacco.apk";
const SKIP_KEY = "minet-continue-in-browser";
const ENTRY_PATHS = ["/", "/login", "/admin", "/member", "/member/login"];

type Platform = "android" | "ios" | "other";

/**
 * Which phone or tablet is this? Every Android phone AND tablet must get the install page.
 *
 * Android tablets are the tricky ones: Chrome opens websites on them as a "desktop site" by default, and then the
 * browser string says "Linux x86_64" with no word "Android" in it. So besides the Android keyword we also treat a
 * Linux-reporting device whose MAIN pointer is a finger (coarse) as Android. A Linux desktop with a mouse never
 * matches, because its main pointer is fine.
 */
function detectPlatform(): Platform {
  const ua = navigator.userAgent.toLowerCase();
  const uaData = (navigator as any).userAgentData;

  if (/iphone|ipod|ipad/.test(ua)) return "ios";
  // iPadOS asks for the desktop site by default: it says "Macintosh" but has a touch screen
  if (/macintosh/.test(ua) && navigator.maxTouchPoints > 1) return "ios";

  if (/android/.test(ua) || uaData?.platform === "Android") return "android";

  const fingerIsMainPointer = window.matchMedia("(pointer: coarse)").matches;
  const notDesktopOs = !/windows|macintosh|cros|fuchsia/.test(ua);
  if (fingerIsMainPointer && notDesktopOs && navigator.maxTouchPoints > 0 && /linux|x11/.test(ua)) return "android";

  // A narrow touch screen that does not announce itself at all: treat it as a phone
  if (window.innerWidth <= 600 && navigator.maxTouchPoints > 0 && notDesktopOs) return "android";
  return "other";
}

const isStandalone = () =>
  window.matchMedia("(display-mode: standalone)").matches || (window.navigator as any).standalone === true;

// Facebook / Instagram / WhatsApp etc. open links in their own mini-browser, where APK downloads fail
const isInAppBrowser = () => /FBAN|FBAV|FB_IAB|Instagram|WhatsApp|Line\/|MicroMessenger|Twitter|TikTok|Snapchat/i.test(navigator.userAgent);

function InstallApp({ platform, onContinue }: { platform: Platform; onContinue: () => void }) {
  const [apkReady, setApkReady] = useState<boolean | null>(platform === "android" ? null : true);
  const [started, setStarted] = useState(false);
  const [copied, setCopied] = useState(false);
  const inApp = platform === "android" && isInAppBrowser();

  // Do not offer a download that would fail: check the file is really there first
  useEffect(() => {
    if (platform !== "android") return;
    let cancelled = false;
    fetch(APK_URL, { method: "HEAD", cache: "no-store" })
      .then((r) => {
        const type = r.headers.get("content-type") || "";
        if (!cancelled) setApkReady(r.ok && !type.includes("text/html"));
      })
      .catch(() => !cancelled && setApkReady(false));
    return () => {
      cancelled = true;
    };
  }, [platform]);

  const copyLink = async () => {
    try {
      await navigator.clipboard.writeText(window.location.origin);
      setCopied(true);
      setTimeout(() => setCopied(false), 2500);
    } catch {
      /* ignore: the address is shown on screen anyway */
    }
  };

  return (
    <div className="min-h-app bg-white flex flex-col items-center justify-center px-6 py-10 text-center">
      <img src={logo} alt="Minet SACCO" className="h-20 w-auto mb-6" />
      <h1 className="text-2xl font-bold text-gray-900">Minet SACCO</h1>
      <p className="mt-2 text-gray-600 max-w-xs">
        Get the app to see your savings, loans and statements.
      </p>

      <div className="mt-8 w-full max-w-xs space-y-4">
        {platform === "android" && !inApp && apkReady !== false && (
          <>
            <a href={APK_URL} download="minet-sacco.apk" onClick={() => setStarted(true)} className="block">
              <Button size="lg" className="w-full h-14 text-lg font-semibold" disabled={apkReady === null}>
                <Download className="h-5 w-5 mr-2" />
                Install app
              </Button>
            </a>
            {started && (
              <p className="text-sm text-gray-600">
                Download started. When it finishes, open the file to install. If Android asks, allow installs from this browser.
              </p>
            )}
          </>
        )}

        {platform === "android" && inApp && (
          <div className="rounded-lg border border-amber-300 bg-amber-50 p-4 text-sm text-amber-900 text-left">
            <p className="font-medium">Open this page in Chrome to install</p>
            <p className="mt-1">Downloads are blocked inside this app. Copy the address and paste it in Chrome.</p>
            <p className="mt-2 font-mono break-all">{window.location.origin}</p>
            <Button type="button" variant="outline" size="sm" className="mt-3" onClick={copyLink}>
              {copied ? <Check className="h-4 w-4 mr-2" /> : <Copy className="h-4 w-4 mr-2" />}
              {copied ? "Copied" : "Copy address"}
            </Button>
          </div>
        )}

        {platform === "android" && !inApp && apkReady === false && (
          <div className="rounded-lg border border-amber-300 bg-amber-50 p-4 text-sm text-amber-900">
            The app download is not available right now. Please try again later, or continue in the browser.
          </div>
        )}

        {platform === "ios" && (
          <div className="rounded-lg border bg-gray-50 p-4 text-left text-sm text-gray-800 space-y-2">
            <p className="font-medium">Add the app to your iPhone</p>
            <p className="flex items-center gap-2"><Share className="h-4 w-4 shrink-0" /> Tap Share at the bottom of Safari</p>
            <p className="flex items-center gap-2"><PlusSquare className="h-4 w-4 shrink-0" /> Choose "Add to Home Screen"</p>
          </div>
        )}
      </div>

      <button type="button" onClick={onContinue} className="mt-8 text-sm text-gray-500 underline underline-offset-2">
        Continue in browser
      </button>
    </div>
  );
}

export function MobileInstallGate({ children }: { children: ReactNode }) {
  const { pathname } = useLocation();
  const { session, loading } = useAuth();
  const [skipped, setSkipped] = useState(() => {
    try {
      return sessionStorage.getItem(SKIP_KEY) === "1";
    } catch {
      return false;
    }
  });

  const platform = detectPlatform();
  const path = pathname.replace(/\/+$/, "") || "/";
  const applies =
    platform !== "other" && !Capacitor.isNativePlatform() && !isStandalone() && ENTRY_PATHS.includes(path);

  if (!applies || skipped) return <>{children}</>;

  // Do not flash the install page at someone who is already signed in
  if (loading) {
    return (
      <div className="flex min-h-app items-center justify-center">
        <div className="animate-spin h-8 w-8 border-4 border-primary border-t-transparent rounded-full" />
      </div>
    );
  }
  if (session) return <>{children}</>;

  return (
    <InstallApp
      platform={platform}
      onContinue={() => {
        try {
          sessionStorage.setItem(SKIP_KEY, "1");
        } catch {
          /* private mode: just skip for this render */
        }
        setSkipped(true);
      }}
    />
  );
}

export default MobileInstallGate;
