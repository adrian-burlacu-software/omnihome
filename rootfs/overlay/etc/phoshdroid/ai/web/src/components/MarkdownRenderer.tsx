import React, { useState } from 'react';
import ReactMarkdown from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { Check, Copy } from 'lucide-react';
import { copyToClipboard, isSafeHref } from '../lib/export.ts';

interface CodeBlockProps {
  language: string;
  code: string;
}

const CodeBlock: React.FC<CodeBlockProps> = ({ language, code }) => {
  const [copied, setCopied] = useState(false);

  const handleCopy = async () => {
    const ok = await copyToClipboard(code);
    if (ok) {
      setCopied(true);
      window.setTimeout(() => setCopied(false), 1600);
    }
  };

  return (
    <div className="md-code-block">
      <div className="md-code-head">
        <span className="md-code-lang">{language || 'text'}</span>
        <span className="md-code-head__spacer" />
        <button
          type="button"
          className="md-code-copy"
          onClick={handleCopy}
          aria-label="Copy code"
        >
          {copied ? <Check size={13} aria-hidden="true" /> : <Copy size={13} aria-hidden="true" />}
          <span>{copied ? 'Copied' : 'Copy'}</span>
        </button>
      </div>
      <pre className="md-code-pre">
        <code>{code}</code>
      </pre>
    </div>
  );
};

interface MarkdownRendererProps {
  text: string;
}

export const MarkdownRenderer: React.FC<MarkdownRendererProps> = ({ text }) => {
  return (
    <div className="md-body">
      <ReactMarkdown
        remarkPlugins={[remarkGfm]}
        components={{
          pre({ children }) {
            const child = React.Children.toArray(children)[0];
            if (React.isValidElement<{ className?: string; children?: React.ReactNode }>(child)) {
              const cls = child.props.className ?? '';
              const langMatch = /language-([^\s]+)/.exec(cls);
              const language = langMatch ? langMatch[1] : '';
              const raw = child.props.children;
              const code = (Array.isArray(raw) ? raw.join('') : String(raw ?? '')).replace(/\n$/, '');
              return <CodeBlock language={language} code={code} />;
            }
            return <pre className="md-code-pre">{children}</pre>;
          },
          code({ className, children, ...rest }) {
            if (className && /language-/.test(className)) {
              return (
                <code className={className} {...rest}>
                  {children}
                </code>
              );
            }
            return (
              <code className="md-inline-code" {...rest}>
                {children}
              </code>
            );
          },
          a({ href, children }) {
            if (!isSafeHref(href)) {
              return <span className="md-unsafe-link">{children}</span>;
            }
            return (
              <a href={href} target="_blank" rel="noopener noreferrer">
                {children}
              </a>
            );
          },
          img({ src, alt }) {
            // The page never fetches a model-written image. A reachable one becomes a figure slot
            // you can open; an absent or unsafe one is the same slot, noted as not shown.
            const caption = (alt ?? '').trim() || 'untitled';
            const href = typeof src === 'string' ? src : undefined;
            if (!isSafeHref(href)) {
              return (
                <span className="md-figure" role="img" aria-label={`Figure not shown: ${caption}`}>
                  <span className="md-figure__cap">{caption}</span>
                  <span className="md-figure__note">not shown</span>
                </span>
              );
            }
            return (
              <a
                className="md-figure md-figure--link"
                href={href}
                target="_blank"
                rel="noopener noreferrer"
                aria-label={`Open figure: ${caption}`}
              >
                <span className="md-figure__cap">{caption}</span>
                <span className="md-figure__note">open</span>
              </a>
            );
          },
          table({ children }) {
            return (
              <div className="md-table-wrap">
                <table>{children}</table>
              </div>
            );
          },
        }}
      >
        {text}
      </ReactMarkdown>
    </div>
  );
};
