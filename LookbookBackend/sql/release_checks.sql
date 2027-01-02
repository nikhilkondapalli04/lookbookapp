-- Read-only preflight. Run in the Supabase SQL editor on staging and production.
-- Expect three tables with RLS true. Review policies for anonymous/public grants.
select schemaname, tablename, rowsecurity
from pg_tables
where schemaname = 'public' and tablename in ('users', 'wardrobe_items', 'worn_logs');

select tablename, policyname, roles, cmd, qual, with_check
from pg_policies
where schemaname = 'public' and tablename in ('users', 'wardrobe_items', 'worn_logs');

-- Both child tables should reference users(id) ON DELETE CASCADE.
-- The category check should include ACCESSORIES.
select conrelid::regclass as relation, conname, pg_get_constraintdef(oid) as definition
from pg_constraint
where conrelid in ('public.wardrobe_items'::regclass, 'public.worn_logs'::regclass)
and contype in ('c', 'f');

-- Counts only. Review legacy references before enabling stricter writes.
select count(*) filter (where image_url like '%/media/files/%') as temporary_links,
       count(*) filter (where image_url is not null and image_url not like 'https://%') as non_https_links
from public.wardrobe_items;
