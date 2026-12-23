"""Lightweight Eureka REST registration + heartbeat task for FastAPI ml-service.
Non-fatal when Eureka is unreachable so DNS fallback (`http://ml-service:8084`) always works.
"""

from __future__ import annotations

import asyncio
import logging
import os
import socket

import httpx

logger = logging.getLogger("ml-service.eureka")


class EurekaRegistrar:
    def __init__(self) -> None:
        self.eureka_uri = os.getenv("EUREKA_URI", "").rstrip("/")
        self.app_name = os.getenv("EUREKA_APP_NAME", "ML-SERVICE").upper()
        self.port = int(os.getenv("SERVER_PORT", "8084"))
        self.host = os.getenv("EUREKA_INSTANCE_HOST", socket.gethostname())
        self.instance_id = f"{self.host}:{self.app_name.lower()}:{self.port}"
        self._task: asyncio.Task | None = None
        self._registered = False

    def _payload(self) -> dict:
        return {
            "instance": {
                "instanceId": self.instance_id,
                "hostName": self.host,
                "app": self.app_name,
                "ipAddr": self.host,
                "status": "UP",
                "port": {"$": self.port, "@enabled": "true"},
                "healthCheckUrl": f"http://{self.host}:{self.port}/health",
                "statusPageUrl": f"http://{self.host}:{self.port}/health",
                "homePageUrl": f"http://{self.host}:{self.port}/",
                "dataCenterInfo": {
                    "@class": "com.netflix.appinfo.InstanceInfo$DefaultDataCenterInfo",
                    "name": "MyOwn",
                },
            }
        }

    async def start(self) -> None:
        if not self.eureka_uri or os.getenv("EUREKA_ENABLED", "true").lower() != "true":
            return
        self._task = asyncio.create_task(self._loop())

    async def _loop(self) -> None:
        async with httpx.AsyncClient(timeout=3.0) as client:
            while True:
                try:
                    if not self._registered:
                        url = f"{self.eureka_uri}/apps/{self.app_name}"
                        r = await client.post(url, json=self._payload())
                        if r.status_code in (200, 204):
                            self._registered = True
                            logger.info("Registered %s with Eureka at %s", self.instance_id, self.eureka_uri)
                    else:
                        hb = f"{self.eureka_uri}/apps/{self.app_name}/{self.instance_id}"
                        r = await client.put(hb)
                        if r.status_code == 404:
                            self._registered = False
                except Exception as exc:
                    logger.debug("Eureka sync skipped (DNS fallback active): %s", exc)
                await asyncio.sleep(30)

    async def stop(self) -> None:
        if self._task:
            self._task.cancel()
        if self._registered and self.eureka_uri:
            try:
                async with httpx.AsyncClient(timeout=2.0) as client:
                    await client.delete(f"{self.eureka_uri}/apps/{self.app_name}/{self.instance_id}")
            except Exception:
                pass
