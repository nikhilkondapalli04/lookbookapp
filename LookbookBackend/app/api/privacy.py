import re

from fastapi import APIRouter
from fastapi.responses import HTMLResponse
from app.core.config import get_settings

router = APIRouter()


@router.get("/privacy", response_class=HTMLResponse)
@router.get("/delete-account", response_class=HTMLResponse)
def privacy():
    email = get_settings().support_email.strip()
    contact = (f'<a href="mailto:{email}?subject=Lookbook%20account%20deletion">{email}</a>'
               if re.fullmatch(r"[A-Za-z0-9._+-]+@[A-Za-z0-9.-]+[.][A-Za-z]{2,}", email)
               else "Support email is not configured.")
    return f"""<!doctype html><html lang="en"><meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <title>Lookbook privacy and account deletion</title>
    <style>body{{font:18px/1.55 system-ui;margin:3rem auto;padding:0 1.2rem;max-width:40rem;color:#213c32}}
    a{{color:#17624e}}h1,h2{{line-height:1.2}}</style>
    <h1>Lookbook privacy and account deletion</h1>
    <h2>Delete your account</h2>
    <p>Sign in again, open Profile and choose Delete account. To request deletion without the app,
    email {contact} from your registered address. We will verify ownership. Never send your password.</p>
    <p>Deletion removes the Firebase login, profile, wardrobe, worn history and account media folder.
    On this device, in-app deletion also clears your saved account data. For other devices or web requests,
    clear app storage on each device. Photos in your own gallery remain yours.</p>
    <h2>What Lookbook processes</h2>
    <p>Firebase authenticates your email or Google account. Our API uses Supabase for your name,
    email, measurements, face colour, style, wardrobe and outfit history. These personalize your outfits.
    Face photos stay on your device. Garment photos you select may go to our server for classification.
    ImageKit stores saved images. Keep image links private and avoid uploading sensitive photos.</p>
    <h2>Optional AI</h2><p>With your permission, Gemini can process garment photos and
    Gemini, OpenAI or Anthropic can receive style, wardrobe details, recent item IDs and your notes
    for recommendations. Avoid personal information in notes. Turn optional AI off in Profile
    to stop future AI requests. Standard server processing still works.</p>
    <h2>Retention and contact</h2><p>Account records remain until deletion. Temporary previews
    expire after 24 hours and are removed on subsequent access or uploads. Offline data is stored
    on your device. Contact {contact} for privacy questions or data requests.</p></html>"""
