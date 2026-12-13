import { useEffect } from "react";
import { Link } from "react-router-dom";
import { ArrowRight, Braces, Check, CircuitBoard, Database, Fingerprint, Gauge, Globe2, RefreshCw, Route, ScanLine } from "lucide-react";
import { Button } from "@/components/ui/button";

const features = [
  { icon: Database, title: "Durable delivery", text: "Accepted events are persisted and queued for each subscribed endpoint." },
  { icon: RefreshCw, title: "Automatic retries", text: "Transient failures are retried within your configured attempt limit and delivery lifetime." },
  { icon: Gauge, title: "Rate limiting", text: "Set endpoint traffic and concurrency limits to respect your receiver’s capacity." },
  { icon: CircuitBoard, title: "Circuit breakers", text: "Unhealthy endpoints get time to recover before delivery attempts resume." },
  { icon: Fingerprint, title: "Idempotency", text: "Safely repeat an event submission using the same idempotency key and request body." },
  { icon: ScanLine, title: "Delivery visibility", text: "Inspect committed attempts, HTTP results and scheduled retries in one workspace." },
];
const steps = [
  { title: "Configure an endpoint", text: "Create an application, define an event type and subscribe a public HTTPS endpoint." },
  { title: "Send an event", text: "Submit JSON using your application API key and a unique idempotency key." },
  { title: "Track the delivery", text: "Follow attempts and outcomes. Inspect failures, cancel pending work or replay eligible deliveries." },
];

export default function LandingPage() {
  useEffect(() => { document.title = "BarbRelay — Reliable webhook delivery"; }, []);
  return <main id="public-content" tabIndex={-1}>
    <section className="public-container landing-hero" aria-labelledby="hero-title">
      <div className="landing-intro">
        <p className="public-eyebrow"><span /> Open source webhook delivery</p>
        <h1 id="hero-title">Reliable webhook delivery,<br /><span>simplified.</span></h1>
        <p className="landing-description">Send events to your endpoints with durable processing, automatic retries and complete delivery visibility.</p>
        <div className="public-actions"><Button asChild><Link to="/sign-up">Get started <ArrowRight size={17} /></Link></Button><Button variant="outline" asChild><Link to="/docs">Read the docs</Link></Button></div>
        <p className="landing-footnote">Your events. Your endpoints. A clearer path between them.</p>
      </div>
      <div className="delivery-illustration" aria-label="Illustrative event delivery flow">
        <div className="illustration-label"><Route size={14} /> ONE EVENT. CONNECTED ENDPOINTS.</div>
        <div className="illustration-source"><Braces size={22} /><div><small>YOUR APPLICATION</small><strong>order.created</strong></div><span className="illustration-status">202 accepted</span></div>
        <div className="illustration-pipeline"><span /><div><Route size={22} /><strong>BarbRelay</strong><small>Persist · route · deliver</small></div><span /></div>
        <div className="illustration-destinations">{["Billing endpoint", "Fulfilment endpoint"].map(name => <div className="illustration-endpoint" key={name}><Globe2 size={19} /><strong>{name}</strong><span><Check size={13} /> HTTP 200</span></div>)}</div>
        <div className="illustration-caption"><span className="illustration-dot" /> Example flow · one delivery per subscription</div>
      </div>
    </section>
    <section className="landing-features" id="features" aria-labelledby="features-title"><div className="public-container">
      <div className="public-section-heading"><p className="public-eyebrow">Built for reliable delivery</p><h2 id="features-title">The controls behind every connection.</h2><p>Keep delivery concerns out of your application. Keep the details within reach.</p></div>
      <div className="feature-grid">{features.map(({ icon: Icon, title, text }) => <article className="feature-card" key={title}><div className="feature-icon"><Icon size={21} strokeWidth={1.6} /></div><h3>{title}</h3><p>{text}</p></article>)}</div>
      <p className="feature-note">Need deeper diagnostics? Optional OpenTelemetry export connects traces, logs and metrics to your observability stack.</p>
    </div></section>
    <section className="public-container landing-how" id="how-it-works" aria-labelledby="how-title"><div className="public-section-heading"><p className="public-eyebrow">How it works</p><h2 id="how-title">From an event to a delivered webhook.</h2><p>Three steps to your first connection.</p></div>
      <ol className="steps-grid">{steps.map((step, index) => <li key={step.title}><span className="step-number">0{index + 1}</span><h3>{step.title}</h3><p>{step.text}</p></li>)}</ol>
      <Link className="public-text-link" to="/docs/getting-started">Follow the getting started guide <ArrowRight size={16} /></Link>
    </section>
    <section className="public-container landing-docs-callout"><div><p className="public-eyebrow">Made to be integrated</p><h2>A small API. A practical guide.</h2><p>Send your first event, verify webhook signatures and understand retry behavior before going live.</p></div><div className="callout-links"><Link to="/docs/sending-events">Send events with cURL <ArrowRight size={16} /></Link><Link to="/docs/signature-verification">Verify webhook signatures <ArrowRight size={16} /></Link><Link to="/docs/api-reference">Explore the API reference <ArrowRight size={16} /></Link></div></section>
    <section className="public-container landing-cta"><div><p className="public-eyebrow">Your next connection starts here</p><h2>Make room for the code<br />you actually want to build.</h2><p>Create a workspace and send your first event.</p></div><Button asChild><Link to="/sign-up">Get started <ArrowRight size={17} /></Link></Button></section>
  </main>;
}
