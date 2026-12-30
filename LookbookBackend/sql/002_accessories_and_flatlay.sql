-- LOOKBOOK Supabase Schema Migration (002_accessories_and_flatlay.sql)
-- Adds ACCESSORIES to wardrobe_items.category check constraint.

alter table public.wardrobe_items
    drop constraint if exists wardrobe_items_category_check;

alter table public.wardrobe_items
    add constraint wardrobe_items_category_check
    check (category in ('TOPS', 'BOTTOMS', 'OUTERWEAR', 'DRESSES', 'SHOES', 'ACCESSORIES', 'UNKNOWN'));
