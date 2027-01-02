from contextlib import asynccontextmanager

from fastapi import FastAPI

from app.api import media, outfits, privacy, recommendations, users, wardrobe
from app.core.clients import ServiceClients, init_clients
from app.core.config import get_settings


@asynccontextmanager
async def lifespan(app: FastAPI):
    settings = get_settings()
    app.state.clients = init_clients(settings)
    yield


app = FastAPI(
    title="LOOKBOOK API",
    version="0.1.0",
    description="Backend API for LOOKBOOK (Firebase Auth, Supabase, ImageKit, AI Recommendations)",
    lifespan=lifespan,
)

app.include_router(privacy.router)
app.include_router(users.router)
app.include_router(media.router)
app.include_router(wardrobe.router)
app.include_router(outfits.router)
app.include_router(recommendations.router)


@app.get("/health")
def health():
    settings = get_settings()
    clients: ServiceClients | None = getattr(app.state, "clients", None)
    return {
        "status": "ok",
        "env": settings.app_env,
        "services": clients.status if clients else {},
    }
