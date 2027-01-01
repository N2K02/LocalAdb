use localadb_shizuku_supervisor::{
    cancel_generation, prepare_generation, supervise_existing_starter, CancelProof,
};
fn main() {
    // Three fixed management modes. The only value is an in-app generated
    // fixed 32-hex generation; no path, PID, command or identity is accepted.
    let args: Vec<_> = std::env::args_os().collect();
    let Some((mode, generation)) = args
        .get(1)
        .and_then(|v| v.to_str())
        .zip(args.get(2).and_then(|v| v.to_str()))
        .filter(|_| args.len() == 3)
    else {
        println!("localadb_supervisor:unsupported");
        std::process::exit(64)
    };
    if generation.len() != 32
        || !generation
            .bytes()
            .all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
    {
        println!("localadb_supervisor:unsupported");
        std::process::exit(64)
    }
    let (result, marker) = match mode {
        "--prepare" => (prepare_generation(generation), "prepared"),
        "--launch" => (supervise_existing_starter(generation), "starter_finished"),
        "--cancel" => match cancel_generation(generation) {
            Ok(CancelProof::NoStarterSpawn) => (Ok(()), "cancel_acknowledged_idle"),
            Ok(CancelProof::MayHaveSpawned) => (Ok(()), "cancel_acknowledged_started"),
            Err(failure) => (Err(failure), "cancel_unconfirmed"),
        },
        _ => {
            println!("localadb_supervisor:unsupported");
            std::process::exit(64)
        }
    };
    match result {
        Ok(()) => println!("localadb_supervisor:{marker}"),
        Err(failure) => {
            println!("localadb_supervisor:{}", failure.label());
            std::process::exit(1)
        }
    }
}
