-- ANCHOR Supabase device-registration migration
-- Run after the supplied ANCHOR v2 schema. Safe to re-run.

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

insert into public.profiles (id)
select id from auth.users on conflict (id) do nothing;

drop trigger if exists anchor_auth_user_profile on auth.users;
create trigger anchor_auth_user_profile
after insert on auth.users
for each row execute function public.anchor_create_profile();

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

-- Validate the device ID used by sync_push and update its last-seen timestamp.
-- sync_push sets records.updated_by to p_device on every accepted upsert/delete.
create or replace function public.anchor_validate_record_device()
returns trigger
language plpgsql
security definer
set search_path = public
as $$
declare
  owner_id uuid;
begin
  if new.updated_by is not null then
    select user_id into owner_id
      from public.devices
     where id = new.updated_by;
    if owner_id is distinct from new.user_id then
      raise exception 'device_not_registered' using errcode = '42501';
    end if;
    update public.devices set last_seen_at = now()
     where id = new.updated_by and user_id = new.user_id;
  end if;
  return new;
end;
$$;

drop trigger if exists anchor_records_device_guard on public.records;
create trigger anchor_records_device_guard
before update on public.records
for each row execute function public.anchor_validate_record_device();

-- Clients read their own profile/device rows but all writes use narrow RPCs.
drop policy if exists "own profile" on public.profiles;
create policy "own profile" on public.profiles
  for select to authenticated using (id = auth.uid());
drop policy if exists "own devices" on public.devices;
create policy "own devices" on public.devices
  for select to authenticated using (user_id = auth.uid());

revoke insert, update, delete on public.profiles, public.devices from authenticated;
grant select on public.profiles, public.devices to authenticated;
revoke all on function public.register_device(uuid, text, text) from public;
grant execute on function public.register_device(uuid, text, text) to authenticated;
revoke all on function public.anchor_validate_record_device() from public;
