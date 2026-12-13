import { useEffect } from "react";
import { Link, NavLink, Outlet, useLocation } from "react-router-dom";
import { Github, Moon, Sun, ArrowUpRight } from "lucide-react";
import { Brand } from "@/components/navigation/brand";
import { Button } from "@/components/ui/button";
import { useTheme } from "@/app/providers/app-providers";
import "./public.css";

export const publicLinks = {
  github: "https://github.com/amardeep033",
  linkedin: "https://www.linkedin.com/in/amardeep033/",
  email: "mailto:amardeep96606@gmail.com",
  license: "https://opensource.org/license/mit/",
};

export default function PublicLayout() {
  const { dark, toggle } = useTheme();
  const { pathname, hash } = useLocation();
  useEffect(() => {
    if (hash) document.getElementById(hash.slice(1))?.scrollIntoView();
    else window.scrollTo(0, 0);
  }, [pathname, hash]);
  return <div className="public-site">
    <a className="public-skip" href="#public-content">Skip to content</a>
    <header className="public-header"><div className="public-container public-header-inner">
      <Link to="/" aria-label="BarbRelay home"><Brand /></Link>
      <nav className="public-nav" aria-label="Main navigation">
        <NavLink to="/docs">Docs</NavLink>
        <a className="public-github-nav" href={publicLinks.github} target="_blank" rel="noopener noreferrer"><Github size={15} aria-hidden="true" />GitHub</a>
        <Link className="public-sign-in" to="/sign-in">Sign in <ArrowUpRight size={14} aria-hidden="true" /></Link>
        <Button variant="ghost" size="icon" onClick={toggle} aria-label={dark ? "Switch to light theme" : "Switch to dark theme"}>{dark ? <Sun size={17} /> : <Moon size={17} />}</Button>
      </nav>
    </div></header>
    <Outlet />
    <footer className="public-footer"><div className="public-container">
      <div className="public-footer-top"><Link to="/" aria-label="BarbRelay home"><Brand /></Link>
        <nav aria-label="Footer navigation"><Link to="/docs">Documentation</Link><a href={publicLinks.github} target="_blank" rel="noopener noreferrer">GitHub</a><a href={publicLinks.linkedin} target="_blank" rel="noopener noreferrer">LinkedIn</a><a href={publicLinks.email}>Email</a></nav>
      </div>
      <div className="public-footer-bottom"><p>© 2026 BarbRelay. Built by <a href={publicLinks.linkedin} target="_blank" rel="noopener noreferrer">Amardeep Kumar</a>.</p><p>Open source under the <a href={publicLinks.license} target="_blank" rel="noopener noreferrer">MIT License</a>.</p></div>
    </div></footer>
  </div>;
}
