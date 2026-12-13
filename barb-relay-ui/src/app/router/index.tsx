import { lazy, Suspense } from "react";
import {
  createBrowserRouter,
  Navigate,
  Link,
  useRouteError,
  useParams,
} from "react-router-dom";
import { Loading } from "@/components/shared/feedback";
import { Button } from "@/components/ui/button";
const PublicLayout = lazy(() => import("@/features/public/public-layout"));
const Landing = lazy(() => import("@/features/public/landing-page"));
const Docs = lazy(() => import("@/features/public/docs-page"));
const Welcome = lazy(() => import("@/features/auth/welcome-page"));
const IncomingRequests = lazy(
  () => import("@/features/incoming/incoming-requests-page"),
);
const Layout = lazy(() => import("@/app/layouts/workspace-layout"));
const Applications = lazy(
  () => import("@/features/applications/applications-page"),
);
const Overview = lazy(() => import("@/features/applications/overview-page"));
const Events = lazy(() => import("@/features/events/event-types-page"));
const Endpoints = lazy(() => import("@/features/endpoints/endpoints-page"));
const Keys = lazy(() => import("@/features/api-keys/api-keys-page"));
const ActivityEvents = lazy(() => import("@/features/activity/events-page"));
const EventDetails = lazy(
  () => import("@/features/activity/event-detail-page"),
);
const Deliveries = lazy(() => import("@/features/activity/deliveries-page"));
const DeliveryDetails = lazy(
  () => import("@/features/activity/delivery-detail-page"),
);
const ClientUsers = lazy(() => import("@/features/workspaces/client-users-page"));
const Home = lazy(() => import("@/app/layouts/workspace-layout").then(module=>({default:module.WorkspaceHome})));
const Audit = lazy(() => import("@/features/workspaces/audit-page"));
const load = (element: React.ReactNode) => (
  <Suspense fallback={<Loading />}>{element}</Suspense>
);
function AuditRedirect() {const {userId}=useParams();return <Navigate to={`/users/${userId}/audit-logs`} replace/>;}
function RouteError() {
  const error = useRouteError();
  return (
    <main className="standalone-error">
      <h1>We couldn’t open this page.</h1>
      <p>
        {error instanceof Error ? error.message : "The page may have moved."}
      </p>
      <Button asChild>
        <Link to="/">Back to BarbRelay</Link>
      </Button>
    </main>
  );
}
export const router = createBrowserRouter([
  { path: "/", element: load(<PublicLayout />), errorElement: <RouteError />, children: [
    { index: true, element: load(<Landing />) },
    { path: "docs", element: <Navigate to="/docs/getting-started" replace /> },
    { path: "docs/:section", element: load(<Docs />) },
  ] },
  { path: "/sign-in", element: load(<Welcome key="sign-in" initialMode="open" />), errorElement: <RouteError /> },
  { path: "/sign-up", element: load(<Welcome key="sign-up" />), errorElement: <RouteError /> },
  {
    path: "/users/:userId",
    element: load(<Layout />),
    errorElement: <RouteError />,
    children: [
      { index: true, element: <Navigate to="overview" replace /> },
      { path: "applications", element: load(<Applications />) },
      { path: "overview", element: load(<Home />) },
      { path: "settings", element: <div/> },
      { path: "audit-logs", element: load(<Audit />) },
      { path: "clients/:clientId", element: load(<ClientUsers />) },
      { path: "clients/:clientId/audit-logs", element: <AuditRedirect/> },
      { path: "apps/:appId/overview", element: load(<Overview />) },
      { path: "apps/:appId/events", element: load(<ActivityEvents />) },
      {
        path: "apps/:appId/incoming-requests",
        element: load(<IncomingRequests />),
      },
      { path: "apps/:appId/events/:eventId", element: load(<EventDetails />) },
      { path: "apps/:appId/deliveries", element: load(<Deliveries />) },
      {
        path: "apps/:appId/deliveries/:deliveryId",
        element: load(<DeliveryDetails />),
      },
      {
        path: "apps/:appId/dead-letters",
        element: load(<Deliveries failed />),
      },
      { path: "apps/:appId/event-types", element: load(<Events />) },
      { path: "apps/:appId/endpoints", element: load(<Endpoints />) },
      { path: "apps/:appId/api-keys", element: load(<Keys />) },
      { path: "apps/:appId/members", element: <Navigate to="../../../overview" replace /> },
      { path: "apps/:appId/audit-logs", element: <AuditRedirect/> },
    ],
  },
  {
    path: "*",
    element: (
      <main className="standalone-error">
        <h1>Page not found</h1>
        <Button asChild>
          <Link to="/">Back to BarbRelay</Link>
        </Button>
      </main>
    ),
  },
]);
