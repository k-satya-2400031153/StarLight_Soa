"""StarLight Polyglot ML Microservice (FastAPI + CPU ONNX Runtime)."""

from __future__ import annotations

import logging
import time
import uuid
from contextlib import asynccontextmanager

from fastapi import FastAPI, Request, Response
from prometheus_client import CONTENT_TYPE_LATEST, Counter, Histogram, generate_latest

from .eureka import EurekaRegistrar
from .inference import ONNXModelEngine
from .schemas import (
    CancellationRiskRequest,
    CancellationRiskResponse,
    PricingRequest,
    PricingResponse,
    ReviewAnalyzeRequest,
    ReviewAnalyzeResponse,
)

logging.basicConfig(
    level=logging.INFO,
    format="%(asctime)s [%(levelname)s] [%(name)s] %(message)s",
)
logger = logging.getLogger("ml-service")

ML_REQUESTS = Counter(
    "ml_inference_requests_total",
    "Total ML inference requests",
    ["endpoint", "model_engine", "status"],
)
ML_LATENCY = Histogram(
    "ml_inference_latency_seconds",
    "ML inference duration in seconds",
    ["endpoint", "model_engine"],
    buckets=(0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1.0),
)

engine: ONNXModelEngine | None = None
registrar = EurekaRegistrar()


def get_engine() -> ONNXModelEngine:
    global engine
    if engine is None:
        engine = ONNXModelEngine()
    return engine


@asynccontextmanager
async def lifespan(_app: FastAPI):
    get_engine()
    await registrar.start()
    yield
    await registrar.stop()


app = FastAPI(
    title="StarLight ML Service (ONNX CPU)",
    version="1.0.0",
    description="Dynamic pricing, cancellation risk, and aspect-based review NLP powered by ONNX Runtime CPU.",
    lifespan=lifespan,
)


@app.middleware("http")
async def correlation_id_middleware(request: Request, call_next):
    cid = request.headers.get("X-Correlation-ID") or str(uuid.uuid4())
    request.state.correlation_id = cid
    t0 = time.perf_counter()
    response: Response = await call_next(request)
    elapsed_ms = (time.perf_counter() - t0) * 1000.0
    response.headers["X-Correlation-ID"] = cid
    if request.url.path != "/metrics":
        logger.info(
            "[cid=%s] %s %s -> %s (%.2f ms)",
            cid, request.method, request.url.path, response.status_code, elapsed_ms,
        )
    return response


@app.get("/health")
def health():
    return get_engine().health_info()


@app.get("/metrics")
def metrics():
    return Response(content=generate_latest(), media_type=CONTENT_TYPE_LATEST)


@app.post("/predict/pricing", response_model=PricingResponse)
def predict_pricing(req: PricingRequest):
    t0 = time.perf_counter()
    res = get_engine().predict_pricing(req)
    ML_LATENCY.labels("/predict/pricing", res["model_engine"]).observe(time.perf_counter() - t0)
    ML_REQUESTS.labels("/predict/pricing", res["model_engine"], "200").inc()
    return res


@app.post("/predict/cancellation-risk", response_model=CancellationRiskResponse)
def predict_cancellation_risk(req: CancellationRiskRequest):
    t0 = time.perf_counter()
    res = get_engine().predict_cancellation_risk(req)
    ML_LATENCY.labels("/predict/cancellation-risk", res["model_engine"]).observe(time.perf_counter() - t0)
    ML_REQUESTS.labels("/predict/cancellation-risk", res["model_engine"], "200").inc()
    return res


@app.post("/analyze/review", response_model=ReviewAnalyzeResponse)
def analyze_review(req: ReviewAnalyzeRequest):
    t0 = time.perf_counter()
    res = get_engine().analyze_review(req.title or "", req.comment)
    ML_LATENCY.labels("/analyze/review", res["model_engine"]).observe(time.perf_counter() - t0)
    ML_REQUESTS.labels("/analyze/review", res["model_engine"], "200").inc()
    return res
