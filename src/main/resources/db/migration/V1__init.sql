create table customer (
    id         bigserial    primary key,
    name       varchar(200) not null,
    email      varchar(320) not null unique,
    created_at timestamp    not null
);

-- written by com.example.logdemo.logging.DatabaseLogAppender
create table app_log (
    id          bigserial    primary key,
    logged_at   timestamp    not null,
    level       varchar(10)  not null,
    logger      varchar(255) not null,
    thread      varchar(255),
    message     text,
    trace_id    varchar(64),
    stack_trace text
);

create index app_log_logged_at_idx on app_log (logged_at);
