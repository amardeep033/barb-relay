import { useEffect } from "react";
import { ArrowLeft, ArrowRight, BookOpen, ExternalLink } from "lucide-react";
import { Link, NavLink, useParams } from "react-router-dom";
import { guides } from "./docs-content";
import { publicLinks } from "./public-layout";

export default function DocsPage() {
  const { section = "getting-started" } = useParams();
  const guide = guides.find(item => item.slug === section);
  const index = guides.findIndex(item => item.slug === section);
  useEffect(() => { document.title = guide ? `${guide.label} — BarbRelay Docs` : "Guide not found — BarbRelay"; }, [guide]);
  return <main id="public-content" className="public-container docs-layout" tabIndex={-1}>
    <aside className="docs-sidebar"><p><BookOpen size={16} /> Documentation</p><nav aria-label="Documentation">{guides.map(item => <NavLink key={item.slug} to={`/docs/${item.slug}`}>{item.label}</NavLink>)}</nav><div className="docs-sidebar-note">Architecture, schema and benchmarks live in the project repository.<a href={publicLinks.github} target="_blank" rel="noopener noreferrer">Visit GitHub <ExternalLink size={12} /></a></div></aside>
    {guide ? <article className="docs-article"><header><p className="public-eyebrow">BarbRelay / Documentation</p><h1>{guide.title}</h1><p className="docs-description">{guide.description}</p></header><div className="docs-prose">{guide.content}</div><nav className="docs-pagination" aria-label="More guides">{index > 0 ? <Link to={`/docs/${guides[index - 1].slug}`}><ArrowLeft size={16} /><span><small>Previous</small>{guides[index - 1].label}</span></Link> : <span />}{index < guides.length - 1 ? <Link to={`/docs/${guides[index + 1].slug}`}><span><small>Next</small>{guides[index + 1].label}</span><ArrowRight size={16} /></Link> : <Link to="/sign-up">Create a workspace <ArrowRight size={16} /></Link>}</nav></article> : <article className="docs-article"><h1>Guide not found</h1><p>Choose a guide from the navigation or <Link to="/docs/getting-started">start here</Link>.</p></article>}
  </main>;
}
