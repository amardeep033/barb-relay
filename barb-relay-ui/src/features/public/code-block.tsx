import { useState } from "react";
import { Check, Copy } from "lucide-react";

export function CodeBlock({ code, label }: { code: string; label: string }) {
  const [status, setStatus] = useState<"idle" | "copied" | "error">("idle");
  async function copy() {
    try { await navigator.clipboard.writeText(code); setStatus("copied"); }
    catch { setStatus("error"); }
  }
  return <div className="public-code"><div className="public-code-header"><span>{label}</span><button type="button" onClick={copy} aria-label={`Copy ${label}`}>{status === "copied" ? <Check size={14} /> : <Copy size={14} />}<span aria-live="polite">{status === "copied" ? "Copied" : status === "error" ? "Copy unavailable" : "Copy"}</span></button></div><pre tabIndex={0} aria-label={label}><code>{code}</code></pre></div>;
}
