// Serves the static site and keeps a single indexable origin: https://foundgine.io
const APEX = "foundgine.io";

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const ours = url.hostname === APEX || url.hostname.endsWith("." + APEX);
    // url.port is empty for the default port; Cloudflare also accepts others (8080, 8443, ...).
    if (ours && (url.hostname !== APEX || url.protocol !== "https:" || url.port !== "")) {
      url.hostname = APEX;
      url.protocol = "https:";
      url.port = "";
      return Response.redirect(url.toString(), 301);
    }
    const response = await env.ASSETS.fetch(request);
    if (ours) return response;
    // Preview and workers.dev hosts must not compete with the real site.
    const copy = new Response(response.body, response);
    copy.headers.set("X-Robots-Tag", "noindex");
    return copy;
  },
};
