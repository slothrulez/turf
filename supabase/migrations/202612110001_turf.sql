-- TURF optional shared multiplayer backend. Territory updates run inside one locked transaction,
-- so two players cannot both keep the same overlapping ground.
create extension if not exists postgis with schema extensions;

create table if not exists public.turf_profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  handle text not null,
  team text not null default 'Independent',
  color text not null default '#46F0C8',
  created_at timestamptz not null default now()
);

create or replace function public.turf_new_player()
returns trigger language plpgsql security definer set search_path = public, auth, extensions, pg_temp as $$
begin
  insert into public.turf_profiles(id, handle, team, color)
  values (
    new.id,
    coalesce(nullif(trim(new.raw_user_meta_data->>'display_name'), ''), split_part(coalesce(new.email, 'Rider'), '@', 1)),
    coalesce(nullif(trim(new.raw_user_meta_data->>'team_name'), ''), 'Independent'),
    (array['#46F0C8','#A88BFF','#FF805B','#FFC857','#64B5F6','#FF6FAE','#7DDC79','#E2A5FF'])[1 + mod(abs(hashtext(new.id::text)::bigint), 8)::integer]
  ) on conflict (id) do nothing;
  return new;
end;
$$;

drop trigger if exists turf_auth_player on auth.users;
create trigger turf_auth_player after insert on auth.users
for each row execute function public.turf_new_player();

create or replace function public.upsert_turf_profile(p_handle text, p_team text)
returns jsonb language plpgsql security definer set search_path = public, auth, extensions, pg_temp as $$
declare
  v_player uuid := auth.uid();
  v_profile public.turf_profiles%rowtype;
begin
  if v_player is null then raise exception 'Sign in to create a player profile'; end if;
  insert into public.turf_profiles(id, handle, team, color)
  values (
    v_player,
    coalesce(nullif(trim(p_handle), ''), 'Rider'),
    coalesce(nullif(trim(p_team), ''), 'Independent'),
    (array['#46F0C8','#A88BFF','#FF805B','#FFC857','#64B5F6','#FF6FAE','#7DDC79','#E2A5FF'])[1 + mod(abs(hashtext(v_player::text)::bigint), 8)::integer]
  )
  on conflict (id) do update set
    handle = excluded.handle,
    team = excluded.team
  returning * into v_profile;
  return jsonb_build_object('id', v_profile.id, 'handle', v_profile.handle, 'team', v_profile.team, 'color', v_profile.color);
end;
$$;
revoke all on function public.upsert_turf_profile(text, text) from public;
grant execute on function public.upsert_turf_profile(text, text) to authenticated;

create table if not exists public.turf_activities (
  id text primary key,
  player_id uuid not null references public.turf_profiles(id) on delete cascade,
  sport text not null check (sport in ('run', 'ride')),
  distance_m double precision not null default 0 check (distance_m >= 0),
  captured_m2 double precision not null default 0,
  stolen_m2 double precision not null default 0,
  route jsonb not null default '[]'::jsonb,
  created_at timestamptz not null default now()
);

create table if not exists public.turf_territories (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null references public.turf_profiles(id) on delete cascade,
  activity_id text not null references public.turf_activities(id) on delete cascade,
  geom extensions.geometry(MultiPolygon, 4326) not null,
  area_m2 double precision not null default 0,
  status text not null default 'RECENT' check (status in ('SECURE', 'RECENT', 'CONTESTED')),
  contested_until timestamptz,
  captured_at timestamptz not null default now()
);
create index if not exists turf_territories_geom_idx on public.turf_territories using gist (geom);
create index if not exists turf_activities_player_idx on public.turf_activities(player_id, created_at desc);

create table if not exists public.turf_events (
  id uuid primary key default gen_random_uuid(),
  player_id uuid not null references public.turf_profiles(id) on delete cascade,
  activity_id text references public.turf_activities(id) on delete set null,
  message text not null,
  created_at timestamptz not null default now()
);

alter table public.turf_profiles enable row level security;
alter table public.turf_activities enable row level security;
alter table public.turf_territories enable row level security;
alter table public.turf_events enable row level security;

drop policy if exists "TURF profiles are visible to signed-in players" on public.turf_profiles;
create policy "TURF profiles are visible to signed-in players" on public.turf_profiles for select to authenticated using (true);
drop policy if exists "TURF activities are visible to signed-in players" on public.turf_activities;
create policy "TURF activities are visible to signed-in players" on public.turf_activities for select to authenticated using (true);
drop policy if exists "TURF territories are visible to signed-in players" on public.turf_territories;
create policy "TURF territories are visible to signed-in players" on public.turf_territories for select to authenticated using (true);
drop policy if exists "TURF events are visible to signed-in players" on public.turf_events;
create policy "TURF events are visible to signed-in players" on public.turf_events for select to authenticated using (true);

create or replace function public.claim_territory(
  p_activity_id text,
  p_sport text,
  p_distance_m double precision,
  p_created_at timestamptz,
  p_route jsonb,
  p_claim_polygon jsonb
) returns jsonb
language plpgsql security definer set search_path = public, auth, extensions, pg_temp as $$
declare
  v_player uuid := auth.uid();
  v_existing public.turf_activities%rowtype;
  v_geom extensions.geometry(MultiPolygon, 4326);
  v_overlap extensions.geometry;
  v_remainder extensions.geometry;
  v_row record;
  v_area double precision := 0;
  v_own_overlap double precision := 0;
  v_stolen double precision := 0;
  v_captured double precision := 0;
  v_handle text;
  v_message text;
begin
  if v_player is null then raise exception 'Sign in to claim territory'; end if;
  if p_sport not in ('run', 'ride') then raise exception 'Unsupported activity type'; end if;
  if p_distance_m < 0 or p_distance_m > 1000000 then raise exception 'Invalid activity distance'; end if;
  perform pg_advisory_xact_lock(71021);
  select * into v_existing from public.turf_activities where id = p_activity_id and player_id = v_player;
  if found then return jsonb_build_object('captured_m2', v_existing.captured_m2, 'stolen_m2', v_existing.stolen_m2, 'duplicate', true); end if;

  if p_claim_polygon is not null and p_claim_polygon <> 'null'::jsonb then
    v_geom := extensions.st_multi(extensions.st_collectionextract(extensions.st_makevalid(
      extensions.st_setsrid(extensions.st_geomfromgeojson(coalesce(p_claim_polygon->'geometry', p_claim_polygon)::text), 4326)
    ), 3));
    if v_geom is null or extensions.st_isempty(v_geom) then raise exception 'Invalid territory geometry'; end if;
    v_area := extensions.st_area(v_geom::extensions.geography);
    if v_area < 12000 or v_area > 12000000 then raise exception 'Loop area is outside the claim limits'; end if;

    for v_row in select id, owner_id, geom from public.turf_territories where extensions.st_intersects(geom, v_geom) for update loop
      v_overlap := extensions.st_collectionextract(extensions.st_intersection(v_row.geom, v_geom), 3);
      if not extensions.st_isempty(v_overlap) then
        if v_row.owner_id = v_player then
          v_own_overlap := v_own_overlap + extensions.st_area(v_overlap::extensions.geography);
        else
          v_stolen := v_stolen + extensions.st_area(v_overlap::extensions.geography);
        end if;
      end if;
      v_remainder := extensions.st_multi(extensions.st_collectionextract(extensions.st_makevalid(extensions.st_difference(v_row.geom, v_geom)), 3));
      if v_remainder is null or extensions.st_isempty(v_remainder) or extensions.st_area(v_remainder::extensions.geography) < 1 then
        delete from public.turf_territories where id = v_row.id;
      else
        update public.turf_territories set geom = v_remainder,
          area_m2 = extensions.st_area(v_remainder::extensions.geography), status = 'SECURE', contested_until = null
        where id = v_row.id;
      end if;
    end loop;
    v_captured := greatest(0, v_area - v_own_overlap);
  end if;

  insert into public.turf_activities(id, player_id, sport, distance_m, captured_m2, stolen_m2, route, created_at)
  values(p_activity_id, v_player, p_sport, p_distance_m, v_captured, v_stolen, coalesce(p_route, '[]'::jsonb), coalesce(p_created_at, now()));

  if v_geom is not null and not extensions.st_isempty(v_geom) then
    insert into public.turf_territories(owner_id, activity_id, geom, area_m2, status, contested_until, captured_at)
    values(v_player, p_activity_id, v_geom, v_area, case when v_stolen > 1 then 'CONTESTED' else 'RECENT' end,
      case when v_stolen > 1 then now() + interval '30 minutes' else null end, coalesce(p_created_at, now()));
  end if;

  select handle into v_handle from public.turf_profiles where id = v_player;
  v_message := coalesce(v_handle, 'Player') || ' captured ' || round(v_captured / 1000000.0, 2)::text || ' km²';
  if v_stolen > 1 then v_message := v_message || ' · ' || round(v_stolen / 1000000.0, 2)::text || ' km² stolen'; end if;
  insert into public.turf_events(player_id, activity_id, message) values(v_player, p_activity_id, v_message);
  return jsonb_build_object('captured_m2', v_captured, 'stolen_m2', v_stolen, 'duplicate', false);
end;
$$;
revoke all on function public.claim_territory(text, text, double precision, timestamptz, jsonb, jsonb) from public;
grant execute on function public.claim_territory(text, text, double precision, timestamptz, jsonb, jsonb) to authenticated;

create or replace function public.turf_snapshot() returns jsonb
language sql stable security definer set search_path = public, auth, extensions, pg_temp as $$
  select jsonb_build_object(
    'players', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', p.id, 'name', p.handle, 'team', p.team, 'color', p.color,
        'distance_m', coalesce((select sum(a.distance_m) from public.turf_activities a where a.player_id = p.id), 0),
        'territories_captured', coalesce((select count(*) from public.turf_activities a where a.player_id = p.id and a.captured_m2 > 0), 0),
        'territories_stolen', coalesce((select count(*) from public.turf_activities a where a.player_id = p.id and a.stolen_m2 > 0), 0)
      ) order by p.handle)
      from public.turf_profiles p
    ), '[]'::jsonb),
    'territories', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', t.id, 'owner_id', t.owner_id, 'activity_id', t.activity_id,
        'area_m2', t.area_m2,
        'status', case when t.contested_until > now() then 'CONTESTED' when t.status = 'RECENT' and t.captured_at > now() - interval '15 minutes' then 'RECENT' else 'SECURE' end,
        'captured_at', t.captured_at, 'geometry', extensions.st_asgeojson(t.geom)::jsonb
      ) order by t.captured_at desc)
      from public.turf_territories t
    ), '[]'::jsonb),
    'activities', coalesce((
      select jsonb_agg(jsonb_build_object('id', a.id, 'player_id', a.player_id, 'sport', a.sport, 'distance_m', a.distance_m,
        'captured_m2', a.captured_m2, 'stolen_m2', a.stolen_m2, 'route', a.route, 'created_at', a.created_at) order by a.created_at desc)
      from (select * from public.turf_activities order by created_at desc limit 100) a
    ), '[]'::jsonb),
    'events', coalesce((
      select jsonb_agg(jsonb_build_object('id', e.id, 'message', e.message, 'created_at', e.created_at, 'color', p.color) order by e.created_at desc)
      from (select * from public.turf_events order by created_at desc limit 12) e
      join public.turf_profiles p on p.id = e.player_id
    ), '[]'::jsonb)
  );
$$;
revoke all on function public.turf_snapshot() from public;
grant execute on function public.turf_snapshot() to authenticated;

create or replace view public.turf_player_leaderboard with (security_invoker = true) as
select p.id, p.handle, p.team, p.color,
  coalesce((select sum(t.area_m2) from public.turf_territories t where t.owner_id = p.id), 0)::double precision as area_m2,
  coalesce((select sum(a.distance_m) from public.turf_activities a where a.player_id = p.id), 0)::double precision as distance_m,
  coalesce((select count(*) from public.turf_activities a where a.player_id = p.id and a.captured_m2 > 0), 0)::bigint as territories_captured,
  coalesce((select count(*) from public.turf_activities a where a.player_id = p.id and a.stolen_m2 > 0), 0)::bigint as territories_stolen
from public.turf_profiles p;

create or replace view public.turf_team_leaderboard with (security_invoker = true) as
select p.team,
  count(distinct p.id)::bigint as players,
  coalesce(sum(coalesce((select sum(t.area_m2) from public.turf_territories t where t.owner_id = p.id), 0)), 0)::double precision as area_m2,
  coalesce(sum(coalesce((select sum(a.distance_m) from public.turf_activities a where a.player_id = p.id), 0)), 0)::double precision as distance_m
from public.turf_profiles p group by p.team;

grant select on public.turf_player_leaderboard, public.turf_team_leaderboard to authenticated;
