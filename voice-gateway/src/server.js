import { loadConfig } from "./config.js";
import { FileOwnershipStore } from "./ownershipStore.js";
import { createFirebaseVerifier } from "./firebaseVerify.js";
import { createVoiceProviderService } from "./elevenLabsService.js";
import { createVoiceGatewayApp } from "./app.js";

const config = loadConfig(process.env);
const ownershipStore = new FileOwnershipStore(config.ownershipStorePath);
const verifier = createFirebaseVerifier({
  projectId: config.projectId,
  projectNumber: config.projectNumber,
  allowedAppIds: config.allowedAppIds,
  upstreamTimeoutMs: config.upstreamTimeoutMs
});
const providerService = createVoiceProviderService({
  config,
  ownershipStore
});
const { createServer } = createVoiceGatewayApp({
  config,
  verifier,
  providerService
});

const server = createServer();
server.requestTimeout = config.upstreamTimeoutMs + 10_000;
server.headersTimeout = 15_000;

server.listen(config.port, "0.0.0.0", () => {
  console.log(
    JSON.stringify({
      event: "mob_voice_gateway_started",
      port: config.port,
      projectId: config.projectId,
      elevenLabsConfigured: Boolean(config.elevenLabsApiKey),
      fishAudioConfigured: Boolean(config.fishAudioApiKey),
      allowInsecureLocalHttp: config.allowInsecureLocalHttp
    })
  );
});
