-- ANCHOR Supabase schema correction / migration
-- Run after the current ANCHOR v2 schema. Safe to re-run.

-- Create a profile automatically for every new Supabase Auth user.
create or replace function public.anchor_create_profile()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
begin
  insert into public.profiles (id) values (new.id)
  on conflict (id) do nothing;
  return new;
end;
$$;

drop trigger if exists anchor_auth_user_profile on auth.users;
create trigger anchor_auth_user_profile
after insert on auth.users
for each row execute function public.anchor_create_profile();

-- Device registration is a narrow RPC. Clients do not write public.devices directly.
create or replace function public.register_device(
  p_device uuid,
  p_name text,
  p_platform text
)
returns jsonb
language plpgsql
security definer
set search_path = public
as $$
declare
  uid uuid := auth.uid();
  d public.devices%rowtype;
begin
  if uid is null then
    raise exception 'not_authenticated' using errcode = '28000';
  end if;
  if p_platform not in ('android', 'windows') then
    raise exception 'invalid_platform' using errcode = '22023';
  end if;
  insert into public.devices (id, user_id, name, platform, last_seen_at)
  values (p_device, uid, left(coalesce(nullif(trim(p_name), ''), 'ANCHOR device'), 100), p_platform, now())
  on conflict (id) do update
    set name = excluded.name, platform = excluded.platform, last_seen_at = now()
    where public.devices.user_id = uid
  returning * into d;
  if not found then
    raise exception 'device_belongs_to_another_account' using errcode = '42501';
  end if;
  return jsonb_build_object('id', d.id, 'platform', d.platform, 'last_seen_at', d.last_seen_at);
end;
$$;

revoke all on function public.register_device(uuid, text, text) from public;
grant execute on function public.register_device(uuid, text, text) to authenticated;

-- Enforce device ownership inside the push RPC and refresh its last-seen timestamp.
create or replace function public.anchor_assert_device(p_device uuid)
returns void
language plpgsql
security definer
set search_path = public
as $$
begin
  if auth.uid() is null or not exists (
    select 1 from public.devices where id = p_device and user_id = auth.uid()
  ) then
    raise exception 'device_not_registered' using errcode = '42501';
  end if;
  update public.devices set last_seen_at = now()
   where id = p_device and user_id = auth.uid();
end;
$$;

-- Remove direct client write privileges; sync_push and register_device are the write paths.
revoke insert, update, delete on public.profiles, public.devices from authenticated;
grant select on public.profiles, public.devices to authenticated;
revoke all on function public.anchor_assert_device(uuid) from public;

-- Note: update public.sync_push to call public.anchor_assert_device(p_device)
-- immediately after its uid/authentication check. The exact body must be kept in sync
-- with the versioned schema source; do not replace the whole sync function from this patch.
