import { useEffect } from "react";
import { useTranslation } from "react-i18next";
import {
  isRouteErrorResponse,
  Links,
  Meta,
  Outlet,
  Scripts,
  ScrollRestoration,
} from "react-router";

import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { MotionConfig } from "motion/react";
import type { Route } from "./+types/root";
import { useSettingsSubscription } from "~/stores";
import "./app.css";
import { normalizeLanguage } from "./i18n";
import { LiveAnnouncerProvider } from "./components/live-announcer";
import { Toaster } from "./components/ui/sonner";
import { ThemeProvider } from "./components/theme-provider";
import { WebAuthGate } from "./components/web-auth-gate";

const queryClient = new QueryClient();

export const links: Route.LinksFunction = () => [
  { rel: "icon", href: "/favicon.ico", type: "image/x-icon", sizes: "any" },
];

export function Layout({ children }: { children: React.ReactNode }) {
  const { i18n } = useTranslation();
  const lang = normalizeLanguage(i18n.resolvedLanguage ?? i18n.language);

  return (
    <html lang={lang}>
      <head>
        <meta charSet="utf-8" />
        <meta name="viewport" content="width=device-width, initial-scale=1" />
        <Meta />
        <Links />
      </head>
      <body>
        {children}
        <ScrollRestoration />
        <Scripts />
      </body>
    </html>
  );
}

function AppContent() {
  useSettingsSubscription();
  return (
    <ThemeProvider defaultTheme="system">
      <LiveAnnouncerProvider>
        <Outlet />
        <WebAuthGate />
        <Toaster position="top-center" />
      </LiveAnnouncerProvider>
    </ThemeProvider>
  );
}

export default function App() {
  return (
    <QueryClientProvider client={queryClient}>
      <MotionConfig reducedMotion="user">
        <AppContent />
      </MotionConfig>
    </QueryClientProvider>
  );
}

export function HydrateFallback() {
  const { t } = useTranslation();
  return (
    <div
      role="status"
      aria-live="polite"
      className="flex items-center justify-center h-screen w-screen bg-background"
    >
      <span className="sr-only">{t("conversation_sidebar.loading")}</span>
      <div className="flex items-center gap-1.5" aria-hidden="true">
        {[0, 1, 2].map((i) => (
          <div
            key={i}
            className="h-2.5 w-2.5 rounded-full bg-primary animate-bounce"
            style={{ animationDelay: `${i * 0.15}s` }}
          />
        ))}
      </div>
    </div>
  );
}

export function ErrorBoundary({ error }: Route.ErrorBoundaryProps) {
  const { t } = useTranslation("page");
  let message = "Oops!";
  let details = "An unexpected error occurred.";
  let stack: string | undefined;
  const isNotFound = isRouteErrorResponse(error) && error.status === 404;

  if (isRouteErrorResponse(error)) {
    message = isNotFound ? "404" : "Error";
    details = isNotFound ? "The requested page could not be found." : error.statusText || details;
  } else if (import.meta.env.DEV && error && error instanceof Error) {
    details = error.message;
    stack = error.stack;
  }

  const pageTitle = isNotFound
    ? t("error_boundary.not_found_title")
    : t("error_boundary.error_title");

  useEffect(() => {
    document.title = pageTitle;
  }, [pageTitle]);

  return (
    <>
      <title>{pageTitle}</title>
      <main className="flex items-center justify-center min-h-screen bg-background p-4">
        <div className="max-w-md w-full space-y-6 text-center">
          <div className="space-y-3">
            <h1 className="text-6xl font-bold text-primary">{message}</h1>
            <p className="text-lg text-muted-foreground">{details}</p>
          </div>
          {stack && (
            <pre className="text-left text-xs bg-muted p-4 rounded-lg overflow-x-auto max-h-[400px] overflow-y-auto">
              <code className="text-muted-foreground">{stack}</code>
            </pre>
          )}
          <button
            onClick={() => (window.location.href = "/")}
            className="inline-flex items-center justify-center px-6 py-2.5 text-sm font-medium text-primary-foreground bg-primary rounded-md hover:bg-primary/90 transition-colors"
          >
            Back to Home
          </button>
        </div>
      </main>
    </>
  );
}
