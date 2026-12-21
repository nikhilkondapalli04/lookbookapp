import base64

from fastapi import APIRouter, Depends, File, HTTPException, UploadFile, status
from imagekitio import ImageKit
from imagekitio.models.UploadFileRequestOptions import UploadFileRequestOptions

from app.core.auth import FirebaseIdentity, get_clients, verify_firebase_token
from app.core.clients import ServiceClients
from app.core.config import get_settings

router = APIRouter(prefix="/media", tags=["media"])


def get_imagekit(clients: ServiceClients = Depends(get_clients)) -> ImageKit:
    if clients.imagekit is None:
        raise HTTPException(
            status_code=status.HTTP_503_SERVICE_UNAVAILABLE,
            detail="ImageKit is not configured. Set IMAGEKIT_* keys in .env.",
        )
    return clients.imagekit


@router.get("/imagekit-auth")
def imagekit_auth_params(
    identity: FirebaseIdentity = Depends(verify_firebase_token),
    imagekit: ImageKit = Depends(get_imagekit),
):
    """Return short-lived ImageKit upload signature for direct mobile uploads."""
    settings = get_settings()
    params = imagekit.get_authentication_parameters()
    return {
        **params,
        "publicKey": settings.imagekit_public_key,
        "urlEndpoint": settings.imagekit_url_endpoint,
        "folder": f"/lookbook/{identity.uid}",
    }


@router.post("/upload")
async def upload_image(
    file: UploadFile = File(...),
    identity: FirebaseIdentity = Depends(verify_firebase_token),
    imagekit: ImageKit = Depends(get_imagekit),
):
    """Server-proxied upload to ImageKit under the user's folder."""
    if not file.content_type or not file.content_type.startswith("image/"):
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Only image uploads are supported.",
        )

    raw = await file.read()
    if not raw:
        raise HTTPException(
            status_code=status.HTTP_400_BAD_REQUEST,
            detail="Uploaded file is empty.",
        )

    encoded = base64.b64encode(raw).decode("ascii")
    options = UploadFileRequestOptions(
        folder=f"/lookbook/{identity.uid}",
        use_unique_file_name=True,
    )
    result = imagekit.upload_file(
        file=encoded,
        file_name=file.filename or "garment.jpg",
        options=options,
    )
    return {
        "image_url": result.url,
        "imagekit_file_id": result.file_id,
    }
