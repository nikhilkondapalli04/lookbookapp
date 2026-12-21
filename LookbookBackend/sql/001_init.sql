-- LOOKBOOK Supabase Schema (001_init.sql)
-- Run this in Supabase Dashboard -> SQL Editor.

create extension if not exists "pgcrypto";

-- 1. Users (synced with Firebase Auth UID + normalized email)
create table if not exists public.users (
    id uuid primary key default gen_random_uuid(),
    firebase_uid text not null unique,
    email text not null unique,
    name text not null,
    height_cm integer not null default 170 check (height_cm between 100 and 250),
    weight_kg real not null default 65 check (weight_kg between 25 and 300),
    face_color_label text not null default '',
    face_color_hex text not null default '',
    style text not null default 'Minimalist & Neutral',
    created_at timestamptz not null default now(),
    updated_at timestamptz not null default now()
);

create index if not exists idx_users_firebase_uid on public.users (firebase_uid);
create index if not exists idx_users_email on public.users (email);

create or replace function public.set_updated_at()
returns trigger
language plpgsql
as $$
begin
    new.updated_at = now();
    return new;
end;
$$;

drop trigger if exists trg_users_updated_at on public.users;
create trigger trg_users_updated_at
before update on public.users
for each row execute function public.set_updated_at();

-- 2. Wardrobe Items (matches Android ClothingModels.kt enums + ImageKit metadata)
create table if not exists public.wardrobe_items (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references public.users (id) on delete cascade,
    name text not null,
    brand text not null default '',
    size text not null default '',
    category text not null check (
        category in ('TOPS', 'BOTTOMS', 'OUTERWEAR', 'DRESSES', 'SHOES', 'UNKNOWN')
    ),
    colour text not null check (
        colour in (
            'WHITE', 'BLACK', 'BEIGE', 'GREY', 'NAVY',
            'GREEN', 'BLUE', 'BROWN', 'RED', 'PINK', 'YELLOW', 'MULTI', 'UNKNOWN'
        )
    ),
    pattern text not null default 'SOLID' check (
        pattern in ('SOLID', 'STRIPED', 'CHECKED', 'FLORAL', 'GRAPHIC', 'DENIM', 'UNKNOWN')
    ),
    formality text not null default 'CASUAL' check (
        formality in ('CASUAL', 'SMART_CASUAL', 'FORMAL')
    ),
    vibes text[] not null default '{}',
    image_url text,
    imagekit_file_id text,
    created_at timestamptz not null default now()
);

create index if not exists idx_wardrobe_items_user_id on public.wardrobe_items (user_id);
create index if not exists idx_wardrobe_items_user_category on public.wardrobe_items (user_id, category);

-- 3. Worn Outfit Logs ("Log as Worn Today" history)
create table if not exists public.worn_logs (
    id uuid primary key default gen_random_uuid(),
    user_id uuid not null references public.users (id) on delete cascade,
    outfit_id text not null,
    item_ids text[] not null default '{}',
    occasion text not null check (
        occasion in ('WORK', 'CASUAL', 'WEEKEND', 'FORMAL', 'EVENING')
    ),
    worn_date date not null default current_date,
    created_at timestamptz not null default now()
);

create index if not exists idx_worn_logs_user_date on public.worn_logs (user_id, worn_date desc);

-- 4. Row Level Security (FastAPI uses service_role key; anon/public access is denied)
alter table public.users enable row level security;
alter table public.wardrobe_items enable row level security;
alter table public.worn_logs enable row level security;
