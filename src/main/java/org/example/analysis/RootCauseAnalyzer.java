package org.example.analysis;

import org.example.model.ApiCall;
import org.example.model.LinkResult;

import java.util.List;

/** Rule-based root cause analysis. Maps observed symptoms to likely causes and fixes. */
public final class RootCauseAnalyzer {
    public record Analysis(String cause, String fix) {
    }

    private RootCauseAnalyzer() {
    }

    public static Analysis forLink(LinkResult l) {
        if (l.errorType() != null) {
            return switch (l.errorType()) {
                case "DNS_FAILURE" -> new Analysis(
                        "The hostname does not resolve. The domain is misspelled, expired, or has no DNS record.",
                        "Correct the domain in the link, or remove the link if the site is gone.");
                case "TIMEOUT" -> new Analysis(
                        "The server did not answer within the timeout. It may be overloaded, firewalled, or very slow.",
                        "Check server health and firewall rules. Retry later to tell a transient slowdown from an outage.");
                case "TLS_ERROR" -> new Analysis(
                        "The TLS handshake failed. Either the certificate is expired, self-signed or for another host, or this scanner's Java TLS client could not negotiate with a server that browsers accept.",
                        "Open the URL in a browser first. If it loads there, ignore it. If the browser warns too, renew or reissue the certificate and verify the chain.");
                case "CONNECTION_REFUSED" -> new Analysis(
                        "The host is reachable but nothing accepts connections on that port. The service is down or the port is wrong.",
                        "Start the service or fix the port in the URL.");
                case "REDIRECT_LOOP" -> new Analysis(
                        "The URL redirects in a loop. Typical causes are conflicting HTTP/HTTPS or www/non-www rules.",
                        "Review redirect rules on the server, CDN and application so they converge on one URL.");
                default -> new Analysis("The connection failed for an unclassified network reason: " + l.errorMessage(),
                        "Reproduce with curl -v from another network to see where it breaks.");
            };
        }
        return forStatus(l.status(), l.internal() ? "page or asset" : "external resource");
    }

    public static Analysis forApi(ApiCall c, List<String> consoleErrors) {
        if (c.failure() != null) {
            String f = c.failure();
            boolean cors = consoleErrors.stream().anyMatch(m -> m.toLowerCase().contains("cors")
                    || m.toLowerCase().contains("access-control"));
            if (f.contains("ERR_NAME_NOT_RESOLVED")) {
                return new Analysis("The API hostname does not resolve (DNS).",
                        "Fix the API base URL in the frontend config or restore the DNS record.");
            }
            if (f.contains("ERR_CONNECTION_REFUSED")) {
                return new Analysis("The API server refused the connection. The backend is down or the port is wrong.",
                        "Start the backend or correct the API URL and port.");
            }
            if (f.contains("ERR_CERT") || f.contains("ERR_SSL")) {
                return new Analysis("The API's TLS certificate is invalid or the handshake failed.",
                        "Fix the API certificate (expiry, hostname, chain).");
            }
            if (f.contains("ERR_TIMED_OUT") || f.contains("ERR_CONNECTION_TIMED_OUT")) {
                return new Analysis("The API did not respond in time. The backend or a firewall in front of it is hanging.",
                        "Check backend load, network rules and upstream dependencies.");
            }
            if (f.contains("ERR_BLOCKED_BY_CLIENT")) {
                return new Analysis("A browser extension or content blocker blocked the request.",
                        "Check whether the endpoint path matches an ad/tracker filter and rename it if so.");
            }
            if (cors) {
                return new Analysis("The browser blocked the response because the API sends no valid CORS headers for this origin.",
                        "Add the site origin to Access-Control-Allow-Origin on the API and handle OPTIONS preflight requests.");
            }
            return new Analysis("The request failed before a response arrived (" + f + "). Common causes are CORS rejection, an aborted request, or a dropped connection.",
                    "Inspect the browser console and the API server logs for the same timestamp.");
        }
        return forStatus(c.status(), "API endpoint");
    }

    private static Analysis forStatus(int s, String what) {
        return switch (s) {
            case 400 -> new Analysis("The server rejected the request as malformed (" + what + ").",
                    "Check required parameters, headers and body format sent by the client.");
            case 401 -> new Analysis("Authentication is required and no valid credentials were sent.",
                    "Confirm the client sends a valid token or session. If the URL is meant to be public, fix the server auth rules.");
            case 403 -> new Analysis("The server understood the request but refuses it. Causes are missing permissions, WAF or bot protection.",
                    "Check access rules and WAF policy. External sites often block automated clients, so verify manually.");
            case 404 -> new Analysis("The " + what + " does not exist at this path. It was removed, renamed, or the URL has a typo or wrong API version.",
                    "Restore the resource, add a redirect from the old path, or update the reference.");
            case 405 -> new Analysis("The HTTP method is not allowed for this " + what + ".",
                    "Use the method the endpoint supports or enable it on the server.");
            case 408 -> new Analysis("The server timed out waiting for the request.", "Check network quality and server timeouts.");
            case 410 -> new Analysis("The " + what + " was deliberately removed and is gone permanently.",
                    "Remove or replace the reference.");
            case 429 -> new Analysis("The server is rate limiting this client.",
                    "Reduce request frequency or add backoff. If the site's own calls are limited, raise the quota.");
            case 500 -> new Analysis("An unhandled exception occurred on the server.",
                    "Find the stack trace in server logs around the request time and fix the failing code path.");
            case 502 -> new Analysis("A gateway or proxy received an invalid response from the upstream service.",
                    "Check that the upstream app is running and healthy, and the proxy points to the right target.");
            case 503 -> new Analysis("The service is unavailable. It is overloaded, deploying, or in maintenance.",
                    "Check capacity and deployment status. Add health checks and autoscaling if this recurs.");
            case 504 -> new Analysis("A gateway timed out waiting for the upstream service. The backend is too slow or hung.",
                    "Profile the slow backend call, then raise proxy timeouts only if the work is legitimately long.");
            default -> s >= 500
                    ? new Analysis("The server returned " + s + ", a server-side failure.", "Check server logs for the request time.")
                    : s >= 400
                    ? new Analysis("The server returned client error " + s + " for this " + what + ".", "Verify the request and URL.")
                    : new Analysis("Unexpected status " + s + ".", "Review the response manually.");
        };
    }
}
